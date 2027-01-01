# Boundary and equivalence test design

[Test strategy](test-strategy.md) · [Test commands](../testing.md) · [Postman collection](../../tests/postman/collections/boundary-value-analysis.postman_collection.json)

Open **API-122** in Postman. Compare `TC-N-122`, `TC-BVA-122-02-11` and `TC-BVA-122-02-12`. The query changes from `page=1&size=50` to `page=1&size=101` and then `page=1&size=102`. The last two requests hit the same invalid class and two different boundary points. Each case is a standalone request. No Python process or iteration data is needed to inspect the inputs.

## Read the trace

| File | Key and purpose |
| --- | --- |
| [Functions](../../tests/design/core-functions.csv) | Operation → canonical method, path, contract, handler, actor, candidate requirements and techniques |
| [Inputs](../../tests/design/core-inputs.csv) | Input ID → field, location, requiredness, schema limits, effective limits, units and constraints |
| [Equivalence partitions](../../tests/design/equivalence-partitions.csv) | V or X tag → one scoped condition and all linked cases |
| [Boundary points](../../tests/design/core-boundaries.csv) | B tag → exact value, position, unit, owning layer and partition |
| [Controls](../../tests/design/nominal-inputs.csv) | Nominal ID → complete control input and fixture preconditions |
| [HTTP cases](../../tests/design/bva-test-matrix.csv) | Case ID → actual vector, fixed measurements, expected HTTP and code, assertion IDs and first-hit tags |
| [Decision flows](../../tests/design/decision-flows.csv) | FLOW ID → actor, precondition, action, invariant and business reference |

Import the CSV files as UTF-8 with comma delimiters and text columns for identifiers. Preserve leading zeros, long integers and literal JSON. The execution column records the initial state of this design. Retain later attempts separately.

## Select the domain

Start with the representation. A missing query parameter, JSON null, a blank string, a malformed value and an integer below the minimum can reach different rules. Define disjoint conditions within the same domain. Classify an absent or malformed representation before measuring a numeric range. For example, a template name containing a control character targets the character policy even when its raw length is three.

- **V** identifies an accepted class for one rule. A value can be accepted with a default or a cap. Other constraints still apply.
- **X** identifies a rejected class. Give credit only to the condition actually tested. A 401 from a missing token cannot prove the size validator.
- **B** identifies a particular value and position. In `B-122-02-11`, input `122-02` is queue size and ordinal `11` binds to 101 at Max+1. Preserve IDs when reordering rows. Retire a changed definition and allocate a new ID.
- **TC-N**, **TC-BVA** and **TC-SHAPE** identify a control, a single measured change and a representation probe. Each maps to `AS-…-INPUT` and `AS-…-RESULT`. A collection guard checks the input before sending. The test hook verifies it again and evaluates the response.

For integer bounds use both endpoint neighborhoods with offsets −2, −1, 0, +1 and +2. Add both neighboring integers around a fractional midpoint or one exact midpoint. Merge coincident values and retain every applicable label. For scores the chosen increment is 0.01. Negative lengths and counts cannot be sent. A one-sided limit contributes only its documented neighborhood plus any explicit control. Overflow beyond a parser's range stays at that layer.

Use one variable at a time (OVAT). Keep the method, resource IDs, actor, scope, initial state and every companion value constant. A control shared across axes appears once. Sum the distinct points for each axis, remove those already measured by the control, then add the control once. Count representation cases separately. A success may cover multiple intended control tags. Rejected variants earn no incidental companion tags.

## Worked cases

### API-122 · Manager queue

The selected control is page 1 and size 50. Server defaults for omitted values are page 0 and size 20. Keep an independently ordered fixture of 103 eligible versions, with a foreign version excluded. Q001 through Q103 below stand for actual scoped version IDs.

| Case | Page | Size | Expected observation | Target tags |
| --- | ---: | ---: | --- | --- |
| TC-N-122 | 1 | 50 | 200, Q051–Q100, 3 pages | V-122-01-IN, V-122-02-IN, B-122-01-04, B-122-02-06 |
| TC-BVA-122-01-02 | −1 | 50 | 400 INVALID_REQUEST | X-122-01-LOW, B-122-01-02 |
| TC-BVA-122-02-10 | 1 | 100 | 200, Q101–Q103, 2 pages | V-122-02-IN, B-122-02-10 |
| TC-BVA-122-02-11 | 1 | 101 | 400 INVALID_REQUEST | X-122-02-HIGH, B-122-02-11 |
| TC-BVA-122-02-12 | 1 | 102 | 400 INVALID_REQUEST | X-122-02-HIGH, B-122-02-12 |
| TC-SHAPE-122-02-MISSING | 1 | omitted | 200, Q021–Q040, effective size 20 | V-122-02-MISSING |

Page has five points from −2 through 2. Size has twelve points at −1, 0, 1, 2, 3, 50, 51, 98, 99, 100, 101 and 102. The control covers two points. The count is `1 + (5 − 1) + (12 − 1) + 4 = 20`. The four extra probes omit each parameter or supply `abc`. A fixture configured with maximum 50 must use its own regression profile.

### API-079 · Effective page size

`TC-BVA-079-03-11` changes size to 101 and keeps page 1. S03 accepts it under `V-079-03-CAP`, reports size 100 and returns IDs 101–103 for a 103-job fixture. Verify repository scope and order. A 200 with requested size 101 or the wrong slice fails. API-082 uses the same cap rule.

### API-001 · Character and byte limits

Use one fixed unregistered email. Eleven ASCII trials cover lengths 10–14, 38 and 62–66. For six byte trials keep 40 characters. For byte count n use n − 40 copies of `é` and 80 − n copies of `x`. Use 56 as the control, then 70–74. At 72 bytes expect 201 and at 73 expect 400. A reused email or changed initial state masks this test. Audit the created identity separately with no credential disclosure.

### API-139 · Nested template fields

The control has name length 128, document type 50, structure reference 250, one required section and one required placeholder. Section key, title and description lengths are 50, 100 and 500. Order is 5. Placeholder name, code entity type and binding path lengths are 50, 50 and 128. Formatting rules remain empty.

`TC-BVA-139-07-10` changes only the first section key to length 101. Expect 400 and tags `X-139-07-HIGH B-139-07-10`. At 102 only the B tag is new. Across ten axes, 90 points include seven measured by the same control. Add eight probes for missing, null, blank and control characters on name and document type. This yields `1 + 90 − 7 + 8 = 92` requests. Successful creation checks scope, initial version, ETag and submitted fields. Confirm persistence independently with API-140.

### API-058 · Provider-dependent inputs

Keep the repository, verified actor and current revision fixed. Check the full ref length from 12 to 512 and the maximum of 100 entries. The provider layer also needs existing distinct refs, grammar checks, empty-list disablement, stale changes and no-op replay. Use [the branch regression](../testing.md#boundary-values-and-regression) for the additional count examples 0, 1, 2 and 50. Keep those separate from the five upper-count points in the inventory. A stale revision or invalid ref cannot demonstrate a count rejection.

## Coverage accounting

| Design population | Declared | Static HTTP | Outside static HTTP |
| --- | ---: | ---: | ---: |
| V accepted partitions | 245 | 55 | 190 |
| X rejected partitions | 389 | 89 | 300 |
| B points including controls | 2,068 | 453 | 1,615 |

The 595 input records include 241 measured axes over 70 operations. The other 354 inputs retain explicit review notes. The 12 selected representation tags are included in V and X. The remaining nonnumeric rules need their own partition or decision review. No whole-project coverage percentage follows from these counts.

The 24 HTTP operations include 17 two-parameter lists with 16 cases each, three cursor lists with 12 each, registration with 17, document title with 11, collection name with 10 and template structure with 84. Add 12 representation cases for 442 unique requests. This is also 25 controls, 405 measured variants and 12 shape probes.

Compute distinct tag unions separately for designed, implemented, exercised and passed evidence at a fixed revision and profile. First hits equal the current eligible set minus the earlier union at that stage. For 102 after 101, only `B-122-02-12` is new in design order. If 101 was blocked, 102 can be the first successful observation of `X-122-02-HIGH`. Never sum tag counts to obtain a case count. Keep a zero denominator as N/A. Reconcile retries by case and retain all attempts.

## Isolated execution

**Never point this collection at the shared demo.** Its 130 POST requests include 83 expected creations. Verify the backing databases, caches, roles and test data independently of the loopback restriction. The runner does not seed, reset or clean a fixture. Keep the 312 reads first so new identities, collections, documents and templates cannot change list expectations during the run.

### Choose an evidence scope

| Mode | Selection and behavior | Evidence |
| --- | --- | --- |
| READ | Shared environment, 20 GET folders. POST is disabled. | Ordered IDs, size, totals or cursor, response contract and applicable scope fields |
| REGRESSION | Shared environment, all 24 folders. A new write key and explicit consent are required. | Functional regression. The 130 writes are labeled BATCH WRITE and cannot certify strict one-variable-at-a-time isolation. |
| SINGLE | Private case-specific environment, one request with the original values and fresh state | Strict comparison with the reviewed control. Record the control, independent state check and readback separately. |

The collection retains 442 request objects. The measured inputs remain the values in the case matrix. During batch writes, registration uses a unique 12-character email local part, document creation uses a unique Idempotency-Key and template tests that hold the name length at 128 use a unique 128-character name. The suffix is the eight-character run key followed by the four-digit design ordinal. Tests targeting the name itself retain their full literal value. Collection names also retain their original values. Start with a disposable workspace where those names are available. **Changing only the run key cannot clear previous names.** Use equivalent fresh data before repeating write groups. Confirm that the disposable gateway permits the registration rate used for the authorized test. Record throttling separately.

### Prepare the two files

Import the [collection](../../tests/postman/collections/boundary-value-analysis.postman_collection.json) and a private copy of the [environment template](../../tests/postman/environments/core-bva.postman_environment.json). Run these commands at the repository root. The first invocation creates a new owner-only file with an initial run key. It refuses to overwrite an existing file.

```sh
export BVA_ENV="$HOME/livingdocs-core-bva.postman_environment.json"
export BVA_REPORTS="$HOME/LivingDocs-BVA-reports"
python3 -B tests/postman/run.py bva --init-env "$BVA_ENV"
python3 -B tests/postman/run.py bva --all --dry-run --report "$BVA_REPORTS"
```

Fill the private copy locally. Keep the template in Git blank. If you edit the environment inside Postman, ensure the CLI receives the same local values in a private file. Never share tokens, export them to Git or put them on the command line. Use local values only. Do not place secrets in a team workspace.

| Environment key | How to obtain the value |
| --- | --- |
| bvaOrigin | The actual isolated HTTP gateway on 127.0.0.1 with port 50000–59999 and no trailing slash. Never forward it to demo services. |
| bvaIsolated, bvaProfile | Set the string `true` after isolation review. Verify configured limits and keep `core-default-100`. |
| bvaSha | 40 lowercase hex characters from the deployed candidate revision. A checkout revision alone cannot prove the running image. |
| bvaFixture | 32 lowercase hex characters identifying the approved initial state, e.g. the first 32 characters of the SHA-256 of a sanitized fixture manifest. |
| bvaMode | `READ` for the read suite. Choose `REGRESSION` only for authorized writes. |
| bvaRunKey, bvaWriteConsent | For REGRESSION set a fresh eight-character lowercase hex key and `DISPOSABLE_ONLY`. A new key can be obtained with `python3 -c 'import secrets; print(secrets.token_hex(4))'`. |
| tenantId, workspaceId, repositoryId | Lowercase UUIDs from the isolated tenant and workspace. Use the LivingDocs repository ID expected by S03, never the GitHub numeric ID. |
| documentId, versionId, collectionId, repositoryConnectionId | Existing, mutually consistent scoped records from fixture preparation. Verify active collection and repository binding. |
| Token keys | Short-lived JWTs from actual login sessions for the test actors below. Enter only the token, without a Bearer prefix. |
| ids_… | A JSON array **encoded as an environment string** per GET operation. The array must contain all expected accessible IDs in server order. |

Use a reviewed seed manifest or a separate verified snapshot as the source of expected IDs. Exclude records the actor must not see. Do not copy the response under test into its own expected result. For API-122 put the ordered version IDs in `ids_API-122`. For API-079 use job IDs in `ids_API-079`. Both require at least 103 eligible IDs. Other reads require a nonempty ordered set. Check the implicit default filters, especially PENDING for API-013. Preserve immutable IDs including any history prefix. Use one common fixture with the following routing.

| Token variable | GET operation → ID field | POST |
| --- | --- | --- |
| memberToken | API-012 → requestId | — |
| platformAdminToken | API-013 → requestId, API-174 → tenantId, API-177 → identityId, API-181 → auditId | — |
| ownerToken | LIV-187-OWNER-INVITATIONS → invitationId, LIV-187-OWNER-GRANTS → grantId | — |
| leadToken | API-048 → repositoryConnectionId, API-131 → collectionId, API-138 → templateId | API-132, API-139 |
| developerToken | API-079 → jobId, API-082 → driftIssueId, API-099 → documentId, API-104 → versionId | API-100 |
| staffToken | API-108 → evidence.ref, API-115 → versionId, API-117 → id, API-121 → id | — |
| managerToken | API-122 → versionId, API-125 → approvalDecisionId | — |
| Public | — | API-001 |

Use eligible actors with verified grants for these resources. Assignment to a token variable confers no authority. Keep an independent exclusion case in the fixture. Empty, duplicate or missing oracles block the affected folder.

### Postman Desktop

1. In a private workspace, use **Import** for the collection JSON and the prepared environment JSON. Select your populated copy of **LivingDocs | Core BVA | Disposable only**. Keep redirects disabled. The URL uses `{{bvaOrigin}}` and each protected request uses its actor's token variable. Keep values local and remove conflicting globals or data overrides.
2. Open **LivingDocs | Boundary value analysis** and choose **Run collection**. Use one iteration, no iteration file, no stored cookies and the original folder order. Keep the nominal controls selected. Disable saving variable changes. Keep console output and response data private.
3. For READ select the 20 GET folders. For an authorized REGRESSION run select all 24. Run the collection. A failed control blocks only its dependent variants. A skipped request can be absent from the Desktop totals. Reconcile all selected case IDs before claiming success.
4. Export the run results as JSON into a private directory outside Git. Use the exact same environment for offline reconciliation. The importer requires one iteration, a results array, matching request names, responseCode.code, boolean tests or a single allTests entry, and a matching BVA receipt. Missing or unsupported evidence never earns a pass. If Desktop omits these fields, use Newman on a fresh authorized fixture.

Each operation folder owns its pre-request and test scripts. The runner executes the nominal controls in order. **No preliminary Send is required.** A separate Send cannot prime a later run. For a connectivity check, send only a nominal GET. Each completed case normally records three assertions for input, response and receipt. A full run should therefore contain 442 distinct requests and 1,326 assertions.

If the first control shows **Request could not be sent**, inspect the Postman Console for `BVA BLOCK <case> <stage>`. Check the private environment and isolated host for `LOOPBACK` or `URL`, the ordered snapshot for `ORDERED_IDS`, and the selected actor for `JWT` or `AUTH_SCOPE`. A 401 is a server response. Renew expired sessions and check the actor before retrying. Share only the stage and case ID. Never paste headers or tokens into an issue.

If any writes may have reached the server, preserve the original export and check the fixture before running again. For read-only retests after registration, refresh the expected identity IDs from an independent database snapshot. A new login alone cannot update that list.

```sh
python3 -B tests/postman/run.py bva --all --environment "$BVA_ENV" \
  --import-results "$HOME/Downloads/core-bva-results.json" --report "$BVA_REPORTS"
```

Use `--reads` for a read-only export or `--operation API-122` for one folder. Importing results sends no HTTP requests. Keep raw exports private because they may include sensitive information.

### CLI and Newman

Use Python 3.12, Node 24 and the npm installation of Newman 6.2.3. If the executable is outside PATH, add `--newman /absolute/path/to/newman`. Run the following checks offline. A successful environment check verifies field shape and readiness declarations only. It cannot establish server state or token validity.

```sh
python3 -B -m unittest discover -s tests/postman -p 'test_*.py'
python3 -B tests/postman/run.py bva --reads --check --environment "$BVA_ENV"
python3 -B tests/postman/run.py bva --all --check --allow-write --environment "$BVA_ENV"
```

Choose one live command per fixture. Do not run CLI writes after a Desktop run on the same data.

```sh
python3 -B tests/postman/run.py bva --reads --isolated --environment "$BVA_ENV" --report "$BVA_REPORTS"
python3 -B tests/postman/run.py bva --all --isolated --allow-write \
  --environment "$BVA_ENV" --report "$BVA_REPORTS"
```

Replace `--all` with `--operation API-139`, `--folder API-139` or `--case TC-BVA-139-07-10` for focused execution. With a shared environment the CLI automatically includes necessary controls. A failed folder does not stop independent operations. A nonzero exit indicates a gap or failure. Always inspect the report.

### Strict single case

To reproduce the exact original fields, use a separate minimal private environment with no bvaMode. Include bvaCase, bvaOperation and bvaActor from the matrix, bvaIsolated, bvaProfile, bvaOrigin, bvaFixture, bvaSha, only the UUIDs required by that request, and bvaToken except for registration. For a GET supply bvaOrderedIds. For a POST set bvaFreshWrite to the exact case ID and pass `--allow-write`. Send only that one case after independently restoring equivalent disposable state. Use the same state and account when verifying its control. This runner never restores the database.

### Report and retest

Each `--report` invocation creates a new private directory under the specified parent. Open **Core-BVA.xlsx** or the seven CSV files. Keep **report.json** as the immutable retest input. A dry run records NOT RUN. An absent receipt, a mismatched environment or an unverified control prevents automatic credit. A received response with a failing result assertion is a failed HTTP observation. Confirm which business condition was reached before giving requirement credit.

| Sheet | Interpretation |
| --- | --- |
| Summary | Candidate, fixture, mode, counts, evaluated fraction, pass rate and unique tags with a pass |
| Execution | Selected cases, expected and actual HTTP, field, measurements, evidence class, assertions and first hits |
| Partitions, Boundaries | Entire declared catalog. FULL requires every designed HTTP case for the tag to pass. Unselected and outside-HTTP gaps remain visible. |
| Defects | Failed and blocked cases for triage. Enter issue and fix references in a working copy. A blocked fixture is not automatically a product defect. |
| Retests | Earlier and current attempts for selected cases, with their run IDs and candidate SHAs |
| Traceability | Candidate requirement links and explicit unlinked cases, assertions and passed tags |

After fixing a failure, update the deployed SHA and verified fixture metadata. Use the same evidence mode and a fresh key for write retests. The following reruns failed, blocked and skipped cases plus their controls. Drop `--allow-write` for reads. No automatic retry is performed after a timeout. Check for an existing side effect before repeating a write.

```sh
python3 -B tests/postman/run.py bva --retest "$BVA_REPORTS/<run-id>/report.json" \
  --environment "$BVA_ENV" --isolated --allow-write --report "$BVA_REPORTS"
```

Keep defect and fix references with the [attempt ledger](test-strategy.md#evidence-defects-and-retests). A green regression does not establish the independent state checks, strict OVAT coverage, release acceptance or full requirement verification.
