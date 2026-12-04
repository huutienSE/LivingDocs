import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest


POSTMAN = Path(__file__).resolve().parent
SCRIPT = 'setup-liv164-env.sh'
COLLECTION = 'liv164-developer-document-e2e.postman_collection.json'
SENSITIVE = {'developerJwt', 'outOfScopeDeveloperJwt', 's04WorkloadSecret'}


def bash_executable():
    git = shutil.which('git')
    if os.name == 'nt' and git:
        git_bash = Path(git).parents[1] / 'bin/bash.exe'
        if git_bash.is_file():
            return str(git_bash)
    return 'bash'


class SetupLiv164EnvironmentTest(unittest.TestCase):
    def setUp(self):
        workspace = TemporaryDirectory(dir=POSTMAN.parent.parent)
        self.addCleanup(workspace.cleanup)
        self.root = Path(workspace.name)
        self.postman = self.root / 'tests/postman'
        self.postman.mkdir(parents=True)
        for name in (SCRIPT, COLLECTION):
            shutil.copyfile(POSTMAN / name, self.postman / name)

    def run_script(self, **inputs):
        env = {key: value for key, value in os.environ.items() if not key.startswith('LIV164_')}
        env.update(inputs, PYTHONUTF8='1')
        env['PATH'] = str(Path(sys.executable).parent) + os.pathsep + env['PATH']
        return subprocess.run([bash_executable(), SCRIPT], cwd=self.postman, env=env,
                              text=True, encoding='utf-8', capture_output=True, check=False)

    def generated_file(self, result):
        self.assertEqual(result.returncode, 0, result.stderr)
        prefix = 'Postman environment: '
        paths = [line.removeprefix(prefix) for line in result.stdout.splitlines() if line.startswith(prefix)]
        self.assertEqual(len(paths), 1)
        path = Path(paths[0])
        self.assertTrue(path.is_relative_to(self.root / 'backend/document-governance-service/target'))
        return path

    def test_template_matches_collection_defaults_and_keeps_credentials_blank(self):
        result = self.run_script(LIV164_DEVELOPER_JWT='fake-jwt', LIV164_S04_WORKLOAD_SECRET='fake-secret')
        path = self.generated_file(result)
        if os.name != 'nt':
            self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)
        environment = json.loads(path.read_text(encoding='utf-8'))
        collection = json.loads((self.postman / COLLECTION).read_text(encoding='utf-8'))
        actual = {item['key']: item['value'] for item in environment['values']}
        self.assertEqual(actual, {item['key']: '' if item['key'] in SENSITIVE else item['value']
                                  for item in collection['variable']})
        self.assertEqual(environment['_postman_variable_scope'], 'environment')
        self.assertEqual({item['key'] for item in environment['values'] if item['type'] == 'secret'}, SENSITIVE)
        self.assertNotIn('fake-jwt', result.stdout)
        self.assertNotIn('fake-secret', result.stdout)

    def test_prefills_urls_and_scope_in_a_new_file_each_run(self):
        uuid = '12345678-ABCD-4567-8ABC-123456789ABC'
        inputs = {
            'LIV164_S01_BASE_URL': 'http://127.0.0.1:18481/',
            'LIV164_S02_BASE_URL': 'http://127.0.0.1:18482/',
            'LIV164_GATEWAY_BASE_URL': 'http://127.0.0.1:18480/',
            'LIV164_TENANT_ID': uuid,
            'LIV164_WORKSPACE_ID': uuid,
            'LIV164_REPOSITORY_CONNECTION_ID': uuid,
            'LIV164_COLLECTION_ID': uuid,
        }
        first = self.generated_file(self.run_script(**inputs))
        second = self.generated_file(self.run_script(**inputs))
        self.assertNotEqual(first, second)
        values = {item['key']: item['value'] for item in json.loads(second.read_text(encoding='utf-8'))['values']}
        self.assertEqual([values[key] for key in ('s01Base', 's02Base', 's04Base')],
                         ['http://127.0.0.1:18481', 'http://127.0.0.1:18482', 'http://127.0.0.1:18480'])
        for key in ('tenantId', 'workspaceId', 'repositoryConnectionId', 'collectionId'):
            self.assertEqual(values[key], uuid.lower())

    def test_invalid_uuid_fails_without_generating_an_environment(self):
        result = self.run_script(LIV164_COLLECTION_ID='bad-uuid')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('LIV164_COLLECTION_ID must contain a valid UUID.', result.stderr)
        self.assertFalse(list(self.root.glob('backend/**/PRIVATE.postman_environment.json')))


if __name__ == '__main__':
    unittest.main()
