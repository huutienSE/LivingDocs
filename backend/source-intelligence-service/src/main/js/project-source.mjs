import { createHash } from "node:crypto";
import { posix } from "node:path";
import { isMainThread, parentPort, Worker, workerData } from "node:worker_threads";
import { parse } from "@babel/parser";

const MAX_FILES_PER_SNAPSHOT = 64;
const MAX_FILE_BYTES = 128 * 1024;
const MAX_SOURCE_BYTES = 2 * 1024 * 1024;
const MAX_INPUT_BYTES = 4 * 1024 * 1024;
const MAX_NODES_PER_FILE = 25_000;
const MAX_AST_DEPTH = 128;
const MAX_FACTS_PER_FILE = 2_000;
const MAX_RUN_MS = 8_000;
const JS_PATH = /\.(?:js|jsx)$/;
const SHA = /^(?!0{40}$)[0-9a-f]{40}$/;

const AST_METADATA = new Set([
  "loc", "start", "end", "extra", "errors", "tokens", "comments",
  "leadingComments", "trailingComments", "innerComments",
]);
const FUNCTION_TYPES = new Set([
  "FunctionDeclaration", "FunctionExpression", "ArrowFunctionExpression",
  "ObjectMethod", "ClassMethod", "ClassPrivateMethod",
]);
const CONTROL_TYPES = new Set([
  "IfStatement", "ConditionalExpression", "SwitchStatement", "SwitchCase", "TryStatement", "CatchClause",
  "ForStatement", "ForInStatement", "ForOfStatement", "WhileStatement", "DoWhileStatement",
  "ReturnStatement", "ThrowStatement", "BreakStatement", "ContinueStatement", "LogicalExpression",
]);

function digest(value) {
  return createHash("sha256").update(value, "utf8").digest("hex");
}

function structuralHash(node) {
  return digest(JSON.stringify(node, (key, value) => AST_METADATA.has(key) ? undefined : value));
}

function isRecord(value) {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function isRepositoryPath(path) {
  return typeof path === "string" && path.length <= 256 && !/[\\\x00-\x1f\x7f]/u.test(path)
    && path.split("/").every((segment) => segment && segment !== "." && segment !== "..");
}

function classification(path) {
  return path.split("/").some((part) => /^(?:tests?|__tests__|specs?|__specs__)$/i.test(part))
    || /\.(?:test|spec)\.(?:js|jsx)$/i.test(path) ? "TEST" : "PRODUCTION";
}

function invalidInput(input) {
  if (!isRecord(input) || !Array.isArray(input.paths) || input.paths.length === 0
    || input.paths.length > MAX_FILES_PER_SNAPSHOT || new Set(input.paths).size !== input.paths.length
    || input.paths.some((path) => !isRepositoryPath(path) || !JS_PATH.test(path))) return "INVALID_PATH_SCOPE";
  let byteCount = 0;
  for (const snapshot of [input.base, input.head]) {
    if (!isRecord(snapshot) || typeof snapshot.sha !== "string" || !SHA.test(snapshot.sha)
      || !isRecord(snapshot.files)) return "INVALID_SNAPSHOT";
    const entries = Object.entries(snapshot.files);
    if (entries.length > MAX_FILES_PER_SNAPSHOT) return "SOURCE_BUDGET_EXCEEDED";
    for (const [path, source] of entries) {
      if (!isRepositoryPath(path) || !JS_PATH.test(path) || (source !== null && typeof source !== "string")) {
        return "INVALID_SNAPSHOT";
      }
      if (source === null) continue;
      const size = Buffer.byteLength(source, "utf8");
      byteCount += size;
      if (size > MAX_FILE_BYTES || byteCount > MAX_SOURCE_BYTES) return "SOURCE_BUDGET_EXCEEDED";
    }
  }
  return input.base.sha === input.head.sha ? "IDENTICAL_SNAPSHOT_SHA" : null;
}

function incomplete(code) {
  return { status: "INCOMPLETE", structuralStatus: "INCOMPLETE", files: [], diagnostics: [{ code }] };
}

function children(node) {
  const result = [];
  for (const [key, value] of Object.entries(node)) {
    if (AST_METADATA.has(key)) continue;
    if (Array.isArray(value)) {
      for (const item of value) {
        if (typeof item?.type === "string") result.push(item);
      }
    } else if (typeof value?.type === "string") {
      result.push(value);
    }
  }
  return result;
}

function nameOf(node) {
  return node?.type === "Identifier" || node?.type === "JSXIdentifier" ? node.name : node?.value;
}

function propertyName(node) {
  if (node.computed) return node.key?.type === "StringLiteral" ? node.key.value : null;
  return nameOf(node.key);
}

function memberLabel(name) {
  return /^[A-Za-z_$][\w$]*$/u.test(name) ? name : `[${JSON.stringify(name)}]`;
}

function referenceParts(node) {
  if (node?.type === "Identifier") return [node.name];
  if (node?.type !== "MemberExpression" && node?.type !== "OptionalMemberExpression") return null;
  const parent = referenceParts(node.object);
  const member = node.computed
    ? (node.property.type === "StringLiteral" ? node.property.value : null)
    : nameOf(node.property);
  return parent && typeof member === "string" ? [...parent, member] : null;
}

function jsxName(node) {
  return node?.type === "JSXMemberExpression" ? `${jsxName(node.object)}.${jsxName(node.property)}`
    : node?.type === "JSXNamespacedName" ? `${jsxName(node.namespace)}:${jsxName(node.name)}` : nameOf(node);
}

function sourceRange(node) {
  return {
    startLine: node.loc.start.line,
    startColumn: node.loc.start.column + 1,
    endLine: node.loc.end.line,
    endColumn: node.loc.end.column + 1,
  };
}

function collectPatternBindings(pattern, result) {
  if (!pattern) return;
  switch (pattern.type) {
    case "Identifier": result.add(pattern.name); break;
    case "AssignmentPattern": collectPatternBindings(pattern.left, result); break;
    case "RestElement": collectPatternBindings(pattern.argument, result); break;
    case "ObjectPattern":
      for (const member of pattern.properties) collectPatternBindings(member.value ?? member, result);
      break;
    case "ArrayPattern":
      for (const member of pattern.elements) collectPatternBindings(member, result);
      break;
  }
}

function addModuleDeclaration(declaration, bindings, exports, exported) {
  if (!declaration) return;
  if (declaration.type === "VariableDeclaration") {
    for (const item of declaration.declarations) {
      if (item.id.type !== "Identifier") continue;
      bindings.set(item.id.name, { node: item.init ?? item, stableMembers: declaration.kind === "const" });
      if (exported) exports.set(item.id.name, { local: item.id.name });
    }
  } else if (declaration.id?.type === "Identifier") {
    bindings.set(declaration.id.name, { node: declaration, stableMembers: false });
    if (exported) exports.set(declaration.id.name, { local: declaration.id.name });
  }
}

function moduleBindings(program) {
  const imports = new Map();
  const exports = new Map();
  const bindings = new Map();
  for (const node of program.body) {
    if (node.type === "ImportDeclaration") {
      for (const item of node.specifiers) {
        const imported = item.type === "ImportDefaultSpecifier" ? "default"
          : item.type === "ImportNamespaceSpecifier" ? "*" : nameOf(item.imported);
        imports.set(item.local.name, { source: node.source.value, imported });
      }
    } else if (node.type === "ExportNamedDeclaration") {
      addModuleDeclaration(node.declaration, bindings, exports, true);
      for (const item of node.specifiers) {
        const exported = nameOf(item.exported);
        exports.set(exported, node.source ? { source: node.source.value, imported: nameOf(item.local) }
          : { local: nameOf(item.local) });
      }
    } else if (node.type === "ExportDefaultDeclaration") {
      addModuleDeclaration(node.declaration, bindings, exports, false);
      if (node.declaration.type === "Identifier") {
        exports.set("default", { local: node.declaration.name });
      } else if (node.declaration.id?.name) {
        exports.set("default", { local: node.declaration.id.name });
      } else {
        exports.set("default", { direct: node.declaration });
      }
    } else {
      addModuleDeclaration(node, bindings, exports, false);
    }
  }
  return { imports, exports, bindings };
}

function parseModule(path, source) {
  try {
    const { program } = parse(source, { sourceType: "unambiguous", plugins: ["jsx"], errorRecovery: false,
      attachComment: false, createImportExpressions: true });
    const pending = [{ node: program, depth: 0 }];
    const bindingCounts = new Map();
    const recordBindings = (pattern) => {
      const names = new Set();
      collectPatternBindings(pattern, names);
      for (const name of names) bindingCounts.set(name, (bindingCounts.get(name) ?? 0) + 1);
    };
    let count = 0;
    while (pending.length > 0) {
      const { node, depth } = pending.pop();
      count += 1;
      if (count > MAX_NODES_PER_FILE || depth > MAX_AST_DEPTH) return { failure: "AST_BUDGET_EXCEEDED" };
      if (node.type === "WithStatement") return { failure: "DYNAMIC_LEXICAL_SCOPE" };
      if (node.type === "VariableDeclarator" || node.type === "ClassDeclaration" || node.type === "ClassExpression") {
        recordBindings(node.id);
      }
      if (node.type === "CatchClause") recordBindings(node.param);
      if (FUNCTION_TYPES.has(node.type)) {
        recordBindings(node.id);
        for (const param of node.params) recordBindings(param);
      }
      for (const child of children(node)) pending.push({ node: child, depth: depth + 1 });
    }
    return { path, program, bindingCounts, contentSha256: digest(source), ...moduleBindings(program) };
  } catch (error) {
    const location = error.loc && { line: error.loc.line, column: error.loc.column + 1 };
    return { failure: error instanceof RangeError ? "AST_BUDGET_EXCEEDED" : "PARSE_ERROR", location };
  }
}

function createSnapshot(input) {
  const modules = new Map();
  return {
    sha: input.sha,
    files: input.files,
    module(path) {
      if (!modules.has(path)) {
        const source = Object.hasOwn(input.files, path) ? input.files[path] : null;
        modules.set(path, typeof source === "string" ? parseModule(path, source) : { failure: "SNAPSHOT_FILE_MISSING" });
      }
      return modules.get(path);
    },
  };
}

function relativeModule(snapshot, from, source) {
  if (typeof source !== "string" || (!source.startsWith("./") && !source.startsWith("../"))) {
    return { status: "UNVERIFIED", reason: "EXTERNAL_OR_UNSUPPORTED_MODULE" };
  }
  const stem = posix.join(posix.dirname(from), source);
  if (!isRepositoryPath(stem)) return { status: "UNVERIFIED", reason: "OUTSIDE_SNAPSHOT" };
  const paths = JS_PATH.test(stem) ? [stem]
    : [`${stem}.js`, `${stem}.jsx`, `${stem}/index.js`, `${stem}/index.jsx`];
  const matches = paths.filter((path) => Object.hasOwn(snapshot.files, path) && typeof snapshot.files[path] === "string");
  if (matches.length !== 1) {
    return { status: "UNVERIFIED", reason: matches.length ? "AMBIGUOUS_MODULE" : "MODULE_NOT_IN_SNAPSHOT",
      dependencyPaths: paths.filter((path) => !Object.hasOwn(snapshot.files, path)) };
  }
  const parsed = snapshot.module(matches[0]);
  return parsed.failure ? { status: "UNVERIFIED", reason: "MODULE_PARSE_INCOMPLETE" } : { parsed };
}

function evidence(snapshot, module, symbol, node) {
  // Locations use one-based UTF-16 columns and an exclusive end, as converted from Babel.
  return { sha: snapshot.sha, path: module.path, symbol, ...sourceRange(node) };
}

function resolveExport(snapshot, module, imported, members, visited = new Set()) {
  const key = JSON.stringify([module.path, imported]);
  if (visited.has(key) || visited.size >= 16) return { status: "UNVERIFIED", reason: "EXPORT_CHAIN_UNVERIFIED" };
  visited.add(key);
  const exposed = module.exports.get(imported);
  if (!exposed) return { status: "UNVERIFIED", reason: "EXPORT_NOT_RESOLVED" };
  const localImport = module.imports.get(exposed.local);
  if (exposed.source || localImport) {
    const link = exposed.source ? exposed : localImport;
    const target = relativeModule(snapshot, module.path, link.source);
    if (!target.parsed) return target;
    const [member, ...rest] = members;
    return link.imported === "*"
      ? resolveExport(snapshot, target.parsed, member, rest, visited)
      : resolveExport(snapshot, target.parsed, link.imported, members, visited);
  }
  const binding = module.bindings.get(exposed.local);
  const node = exposed.direct ?? binding?.node;
  if (!node) return { status: "UNVERIFIED", reason: "EXPORT_NOT_RESOLVED" };
  const symbol = exposed.local ?? imported;
  const base = { status: "STATIC_REFERENCE", declaration: evidence(snapshot, module, symbol, node) };
  if (members.length === 0) return base;
  if (members.length === 1 && binding?.stableMembers && node.type === "ObjectExpression"
    && node.properties.every((property) => property.type !== "SpreadElement" && propertyName(property) != null)) {
    const properties = node.properties.filter((property) => propertyName(property) === members[0]);
    if (properties.length === 1) {
      return { status: "STATIC_REFERENCE",
        declaration: evidence(snapshot, module, `${symbol}.${memberLabel(members[0])}`, properties[0]) };
    }
  }
  return { ...base, status: "UNVERIFIED", reason: "MEMBER_NOT_STATICALLY_RESOLVED" };
}

function directCallableDeclarations(node, owner) {
  const declarations = new Map();
  for (const statement of node.body) {
    const declaration = statement.type === "ExportNamedDeclaration" || statement.type === "ExportDefaultDeclaration"
      ? statement.declaration : statement;
    if (declaration?.type === "FunctionDeclaration" && declaration.id) {
      declarations.set(declaration.id.name, { node: declaration, owner });
    } else if (declaration?.type === "VariableDeclaration" && declaration.kind === "const") {
      for (const item of declaration.declarations) {
        if (item.id.type === "Identifier" && FUNCTION_TYPES.has(item.init?.type)) {
          declarations.set(item.id.name, { node: item.init, owner });
        }
      }
    }
  }
  return declarations;
}

function resolveReference(snapshot, module, parts, scopes) {
  if (!parts) return { status: "UNVERIFIED", reason: "DYNAMIC_REFERENCE" };
  const [root, ...members] = parts;
  const imported = module.imports.get(root);
  if (!imported) {
    if (members.length === 0 && module.bindingCounts.get(root) === 1) {
      const binding = scopes.findLast((scope) => scope.has(root))?.get(root);
      if (binding) {
        const symbol = binding.owner ? `${binding.owner}.${root}` : root;
        return { status: "STATIC_REFERENCE", declaration: evidence(snapshot, module, symbol, binding.node) };
      }
    }
    return { status: "SYNTAX_ONLY" };
  }
  if (module.bindingCounts.has(root)) return { status: "UNVERIFIED", reason: "POSSIBLY_SHADOWED_IMPORT" };
  const target = relativeModule(snapshot, module.path, imported.source);
  if (!target.parsed) return target;
  if (imported.imported !== "*") return resolveExport(snapshot, target.parsed, imported.imported, members);
  const [first, ...remaining] = members;
  return first ? resolveExport(snapshot, target.parsed, first, remaining)
    : { status: "UNVERIFIED", reason: "NAMESPACE_MEMBER_NOT_SPECIFIED" };
}

function containsJsx(node) {
  if (!node || FUNCTION_TYPES.has(node.type)) return false;
  return node.type === "JSXElement" || node.type === "JSXFragment" || children(node).some(containsJsx);
}

function returnsJsx(node) {
  if (!node || FUNCTION_TYPES.has(node.type)) return false;
  return node.type === "ReturnStatement" ? containsJsx(node.argument) : children(node).some(returnsJsx);
}

function functionName(node, parent) {
  if (node.id?.name) return node.id.name;
  if (node.type === "ObjectMethod" || node.type === "ClassMethod" || node.type === "ClassPrivateMethod") {
    const name = propertyName(node);
    return name == null ? "<computed-method>" : memberLabel(String(name));
  }
  if (parent?.type === "VariableDeclarator" && parent.id.type === "Identifier") return parent.id.name;
  if (parent?.type === "ObjectProperty" && parent.value === node) {
    const name = propertyName(parent);
    return name == null ? "<computed-property>" : memberLabel(String(name));
  }
  if (parent?.type === "ExportDefaultDeclaration") return "<default>";
  if (parent?.type === "CallExpression" || parent?.type === "OptionalCallExpression") {
    return `<${referenceParts(parent.callee)?.map(memberLabel).join(".") ?? "dynamic"}:arg${parent.arguments.indexOf(node)}>`;
  }
  return "<anonymous>";
}

function argumentFact(node) {
  return { nodeType: node.type, fingerprint: structuralHash(node) };
}

function branchContext(parent, child, context) {
  if ((parent.type === "IfStatement" || parent.type === "ConditionalExpression")
    && (child === parent.consequent || child === parent.alternate)) {
    return [...context, [parent.type, structuralHash(parent.test), child === parent.consequent ? "THEN" : "ELSE"]];
  }
  if (parent.type === "LogicalExpression" && child === parent.right) {
    return [...context, [parent.type, structuralHash(parent.left), parent.operator]];
  }
  return context;
}

function collectFacts(snapshot, module) {
  const facts = [];
  const add = (kind, owner, name, node, details = {}) => {
    if (facts.length >= MAX_FACTS_PER_FILE) throw new RangeError("Fact budget exceeded");
    const symbol = owner ? `${owner}.${name}` : name;
    facts.push({ kind, owner, symbol, evidence: evidence(snapshot, module, symbol, node),
      fingerprint: structuralHash(node), details });
    return symbol;
  };

  function visit(node, parent, owner, scopes, context) {
    let childOwner = owner;
    const childScopes = node.type === "Program" || node.type === "BlockStatement"
      ? [...scopes, directCallableDeclarations(node, owner)] : scopes;
    if (FUNCTION_TYPES.has(node.type)) {
      const name = functionName(node, parent);
      const jsxReturn = node.body?.type === "BlockStatement" ? returnsJsx(node.body) : containsJsx(node.body);
      const effect = parent?.type === "CallExpression" && parent.arguments[0] === node
        && parent.callee.type === "Identifier" && !module.bindingCounts.has(parent.callee.name)
        && module.imports.get(parent.callee.name)?.source === "react"
        && module.imports.get(parent.callee.name)?.imported === "useEffect";
      const event = parent?.type === "JSXExpressionContainer" && owner.includes(".on");
      childOwner = add("FUNCTION", owner, name, node, {
        async: node.async === true, parameterCount: node.params.length, jsxReturn,
        trigger: effect ? "REACT_EFFECT" : event ? "JSX_CALLBACK" : null,
      });
      if (/^[A-Z]/u.test(name) && jsxReturn) {
        add("COMPONENT", owner, name, node, { basis: "NAMED_JSX_RETURN" });
      }
      // An outer branch controls creation of a function, not control flow inside its body.
      context = [];
    } else if (node.type === "ObjectExpression" && parent?.type === "VariableDeclarator" && parent.id.type === "Identifier") {
      childOwner = owner ? `${owner}.${parent.id.name}` : parent.id.name;
    } else if ((node.type === "ClassDeclaration" || node.type === "ClassExpression") && node.id) {
      childOwner = owner ? `${owner}.${node.id.name}` : node.id.name;
    }

    if (node.type === "ImportDeclaration") {
      add("IMPORT", owner, node.source.value, node, {
        specifier: node.source.value,
        bindings: node.specifiers.map((item) => item.local.name),
      });
    } else if (node.type === "ExportNamedDeclaration" && node.source) {
      add("RE_EXPORT", owner, node.source.value, node, {
        specifier: node.source.value, bindings: node.specifiers.map((item) => nameOf(item.exported)),
      });
    } else if (node.type === "ExportAllDeclaration") {
      add("RE_EXPORT", owner, node.source.value, node, {
        specifier: node.source.value, reference: { status: "UNVERIFIED", reason: "EXPORT_ALL_NOT_RESOLVED" },
      });
    } else if (node.type === "CallExpression" || node.type === "OptionalCallExpression" || node.type === "NewExpression") {
      const parts = referenceParts(node.callee);
      const target = parts?.map(memberLabel).join(".") ?? "<dynamic-call>";
      const reference = ["eval", "Function", "require"].includes(target)
        ? { status: "UNVERIFIED", reason: "RUNTIME_BINDING_NOT_RESOLVED" }
        : resolveReference(snapshot, module, parts, scopes);
      const bindingFingerprint = parent?.type === "VariableDeclarator" && parent.init === node
        ? structuralHash(parent.id) : null;
      add("CALL", owner, target, node, {
        target, reference, bindingFingerprint, controlContext: context, arguments: node.arguments.map(argumentFact),
      });
    } else if (node.type === "ImportExpression") {
      add("IMPORT", owner, "<dynamic-import>", node, {
        reference: { status: "UNVERIFIED", reason: "DYNAMIC_IMPORT" },
      });
    } else if (CONTROL_TYPES.has(node.type)) {
      const predicate = node.test ?? node.discriminant ?? (node.type === "LogicalExpression" ? node.left : null);
      add("CONTROL_FLOW", owner, node.type, node, {
        nodeType: node.type, operator: node.operator ?? null,
        controlContext: context,
        predicateFingerprint: predicate ? structuralHash(predicate) : null,
        hasElse: node.type === "IfStatement" ? node.alternate !== null : null,
      });
    } else if (node.type === "JSXAttribute" && /^on[A-Z]/u.test(jsxName(node.name) ?? "")) {
      const tag = jsxName(parent.name);
      const handler = node.value?.expression;
      const parts = referenceParts(handler);
      const details = { tag, event: jsxName(node.name), handler: parts?.map(memberLabel).join(".") ?? null,
        nodeType: handler?.type ?? null };
      if (parts) details.reference = resolveReference(snapshot, module, parts, scopes);
      childOwner = add("JSX_EVENT", owner, `${tag}.${details.event}`, node, details);
    }

    for (const child of children(node)) visit(child, node, childOwner, childScopes, branchContext(node, child, context));
  }

  visit(module.program, null, "", [], []);
  return facts;
}

function groupFacts(facts) {
  const groups = new Map();
  for (const fact of facts) {
    const key = JSON.stringify([fact.kind, fact.symbol, fact.details.bindingFingerprint, fact.details.controlContext]);
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(fact);
  }
  return groups;
}

function comparisonHash(fact) {
  const reference = fact.details.reference;
  const declaration = reference?.declaration;
  // An import may be redirected with the call syntax unchanged. Ignore locator-only changes.
  return JSON.stringify([fact.fingerprint, reference?.status, reference?.reason, declaration?.path, declaration?.symbol]);
}

function repeatedEvidenceHasUnequalCounts(before, after) {
  const count = (facts) => {
    const counts = new Map();
    for (const fact of facts) {
      const key = comparisonHash(fact);
      counts.set(key, (counts.get(key) ?? 0) + 1);
    }
    return counts;
  };
  const beforeCounts = count(before);
  const afterCounts = count(after);
  return [...beforeCounts].some(([key, size]) => afterCounts.has(key) && afterCounts.get(key) !== size);
}

function matchUniquePredicates(before, after, changes) {
  const byPredicate = (facts) => {
    const result = new Map();
    for (const fact of facts) {
      const key = fact.details.predicateFingerprint;
      if (key) result.set(key, result.has(key) ? null : fact);
    }
    return result;
  };
  const beforeByPredicate = byPredicate(before);
  const afterByPredicate = byPredicate(after);
  const matched = new Set();
  for (const [key, left] of beforeByPredicate) {
    const right = afterByPredicate.get(key);
    if (!left || !right) continue;
    matched.add(left);
    matched.add(right);
    changes.push({ change: "MODIFIED", before: left, after: right });
  }
  return [before.filter((fact) => !matched.has(fact)), after.filter((fact) => !matched.has(fact))];
}

function compareFacts(before, after) {
  const beforeGroups = groupFacts(before);
  const afterGroups = groupFacts(after);
  const changes = [];
  for (const key of [...new Set([...beforeGroups.keys(), ...afterGroups.keys()])].sort()) {
    const beforeGroup = beforeGroups.get(key) ?? [];
    const afterGroup = afterGroups.get(key) ?? [];
    if (repeatedEvidenceHasUnequalCounts(beforeGroup, afterGroup)) {
      // The count changed, but identical occurrences cannot identify a particular removed line.
      changes.push({ change: "AMBIGUOUS", before: beforeGroup, after: afterGroup });
      continue;
    }
    let remainingAfter = [...afterGroup];
    let remainingBefore = [];
    for (const fact of beforeGroup) {
      const index = remainingAfter.findIndex((candidate) => comparisonHash(candidate) === comparisonHash(fact));
      if (index < 0) remainingBefore.push(fact);
      else remainingAfter.splice(index, 1);
    }
    [remainingBefore, remainingAfter] = matchUniquePredicates(remainingBefore, remainingAfter, changes);
    if (remainingBefore.length === 1 && remainingAfter.length === 1) {
      changes.push({ change: "MODIFIED", before: remainingBefore[0], after: remainingAfter[0] });
    } else if (remainingBefore.length && remainingAfter.length) {
      changes.push({ change: "AMBIGUOUS", before: remainingBefore, after: remainingAfter });
    } else {
      for (const fact of remainingBefore) changes.push({ change: "REMOVED", before: fact, after: null });
      for (const fact of remainingAfter) changes.push({ change: "ADDED", before: null, after: fact });
    }
  }
  return changes;
}

function project(snapshot, path) {
  if (!Object.hasOwn(snapshot.files, path)) return { sha: snapshot.sha, state: "INCOMPLETE", reason: "SNAPSHOT_FILE_MISSING" };
  if (snapshot.files[path] === null) return { sha: snapshot.sha, state: "ABSENT", facts: [] };
  const module = snapshot.module(path);
  if (module.failure) return { sha: snapshot.sha, state: "INCOMPLETE", reason: module.failure, location: module.location };
  try {
    return { sha: snapshot.sha, state: "PRESENT", contentSha256: module.contentSha256, facts: collectFacts(snapshot, module) };
  } catch (error) {
    if (!(error instanceof RangeError)) throw error;
    return { sha: snapshot.sha, state: "INCOMPLETE", reason: "FACT_BUDGET_EXCEEDED" };
  }
}

// A deliberately narrow, positive proof of a connected lookup -> choice -> restore flow.
// Nodes and local names stay inside the parser. Only typed observations and locators cross the boundary.
function nodes(root, type) {
  const out = [];
  function visit(n) {
    if (!n) return;
    if (n.type === type) out.push(n);
    for (const child of children(n)) visit(child);
  }
  visit(root);
  return out;
}
const unique = xs => xs.length === 1 ? xs[0] : undefined;
const field = n => n && !n.computed && n.object?.type === "Identifier" && n.property?.type === "Identifier"
  ? [n.object.name, n.property.name] : [];
const named = (node, name) => node?.type === "Identifier" && !!name && node.name === name;
const direct = (root, name) => nodes(root, "CallExpression").filter(c => named(c.callee, name));
const prop = (el, name) => unique(el.attributes.filter(a => a.name?.name === name))?.value?.expression;
const importedModule = (snapshot, m, name) => {
  const link = m.imports.get(name);
  if (!link || m.bindingCounts.has(name)) return;
  const target = relativeModule(snapshot, m.path, link.source).parsed;
  if (target && classification(target.path) === "PRODUCTION") return target;
};

function verifySelection(fn, key) {
  const call = unique(nodes(fn, "CallExpression").filter(c => field(c.callee)[1] === "findIndex"));
  const predicate = call?.arguments[0];
  const item = predicate?.params?.[0]?.properties?.[0];
  const test = predicate?.body;
  const check = test?.argument;
  return fn?.params?.length === 2 && fn.body.body?.length === 1 && fn.body.body[0].argument === call
    && call && field(call.callee)[0] === fn.params[0].name && item?.key?.name === key
    && test?.operator === "!" && field(check?.callee).join(".") === "Object.hasOwn"
    && named(check.arguments[0], fn.params[1].name) && named(check.arguments[1], item.value.name);
}

function flowProof(snapshot, m, facts) {
  if (classification(m.path) !== "PRODUCTION" || !facts.some(f => f.details.trigger === "REACT_EFFECT")) return;
  const effects = nodes(m.program, "CallExpression").filter(c => m.imports.get(c.callee.name)?.source === "react"
    && m.imports.get(c.callee.name).imported === "useEffect" && !m.bindingCounts.has(c.callee.name));
  const vars = nodes(m.program, "VariableDeclarator");
  const variable = name => unique(vars.filter(v => named(v.id, name)));
  const state = setter => unique(vars.filter(v => v.id.type === "ArrayPattern" && named(v.id.elements[1], setter)
    && m.imports.get(v.init?.callee?.name)?.source === "react" && m.imports.get(v.init.callee.name).imported === "useState"
    && !m.bindingCounts.has(v.init.callee.name)))?.id.elements[0]?.name;
  const proofs = [];
  for (const effect of effects) {
    const body = effect.arguments[0]?.body;
    for (const local of nodes(body, "VariableDeclarator")) {
      if (!local.init?.async || direct(body, local.id.name).length !== 1) continue;
      for (const v of nodes(local.init.body, "VariableDeclarator")) {
        const call = v.init?.type === "AwaitExpression" && v.init.argument;
        if (call?.type !== "CallExpression" || !v.id.name) continue;
        const ref = resolveReference(snapshot, m, referenceParts(call.callee), []);
        if (ref.status !== "STATIC_REFERENCE" || ref.declaration.path === m.path) continue;
        const set = unique(nodes(local.init.body, "CallExpression").filter(c => state(c.callee.name)
          && c.arguments[0]?.operator === "??" && c.arguments[0].right.type === "NullLiteral"
          && field(c.arguments[0].left).join(".") === v.id.name + ".data"));
        if (!set) continue;
        const value = state(set.callee.name);
        const chooser = unique(nodes(m.program, "JSXOpeningElement").filter(e =>
          e.attributes.some(a => named(a.value?.expression, value))));
        if (!chooser || chooser.attributes.some(a => a.type === "JSXSpreadAttribute")) continue;
        const tag = chooser.name.name;
        const child = importedModule(snapshot, m, tag);
        const link = m.imports.get(tag);
        const component = child && resolveExport(snapshot, child, link.imported, []).declaration;
        const fn = component && child.bindings.get(component.symbol)?.node;
        const args = fn?.params?.[0]?.properties;
        if (!args) continue;
        const arg = key => unique(args.filter(a => a.key?.name === key))?.value?.name;
        const dataProp = arg(chooser.attributes.find(a => named(a.value?.expression, value)).name.name);
        const callback = unique(chooser.attributes.filter(a => {
          const b = a.value?.expression?.body;
          return b?.type === "CallExpression" && named(b.arguments[0], value) && b.callee.type === "Identifier";
        }));
        const handler = callback?.value.expression.body.callee.name;
        const restore = variable(handler)?.init;
        const param = restore?.params?.[0]?.name;
        if (!param || m.bindingCounts.get(handler) !== 1) continue;
        const conditional = unique(nodes(fn, "LogicalExpression").filter(c => c.operator === "&&"
          && named(c.left, dataProp) && named(propIfElement(c.right, "onClick"), arg(callback.name.name))));
        if (!conditional) continue;
        const button = conditional.right.openingElement.name.name;
        const start = unique(chooser.attributes.filter(a => a.value?.expression?.type === "Identifier"
          && a.value.expression.name !== value && nodes(fn, "JSXOpeningElement").some(e =>
            e.name.name === button && named(prop(e, "onClick"), arg(a.name.name)))));
        const creator = variable(start?.value.expression.name)?.init;
        if (!creator || !direct(creator, handler).length) continue;
        const next = unique(nodes(restore, "VariableDeclarator").filter(x => {
          const c = x.init;
          return c?.type === "CallExpression" && c.callee.type === "Identifier"
            && field(c.arguments[0])[0] === param && c.arguments[1]?.type === "Identifier";
        }));
        if (!next) continue;
        const [items, map] = next.init.arguments;
        const make = unique(nodes(restore, "VariableDeclarator").filter(x => named(x.id, map.name)))?.init;
        if (field(make?.callee).join(".") !== "Object.fromEntries" || m.bindingCounts.has("Object")) continue;
        const mapped = make.arguments[0];
        const mapper = mapped?.arguments?.[0];
        const pair = mapper?.body?.elements;
        if (mapped?.callee?.property?.name !== "map" || field(mapped.callee.object.left)[0] !== param
            || mapped.callee.object.operator !== "??" || !pair || pair.length !== 2
            || field(pair[0])[0] !== mapper.params[0].name || !named(pair[1], mapper.params[0].name)) continue;
        const key = field(pair[0])[1];
        const util = importedModule(snapshot, m, next.init.callee.name);
        const select = util && resolveReference(snapshot, m, [next.init.callee.name], []).declaration;
        const selectFn = select && util.bindings.get(select.symbol)?.node;
        if (!selectFn || util.bindingCounts.has("Object") || !verifySelection(selectFn, key)) continue;
        const writes = nodes(restore, "CallExpression").filter(c => state(c.callee.name));
        const fields = writes.map(c => field(c.arguments[0])).filter(([o]) => o === param).map(([,f]) => f);
        if (!fields.includes(field(items)[1]) || fields.length < 2 || !writes.some(c => named(c.arguments[0], map.name))) continue;
        const missing = n => n?.operator === "===" && named(n.left, next.id.name)
          && n.right?.operator === "-" && n.right.argument?.value === 1;
        const fallback = unique(nodes(restore, "VariableDeclarator").filter(x => missing(x.init?.test)
          && named(x.init.alternate, next.id.name) && x.init.consequent.operator === "-"
          && x.init.consequent.right.value === 1 && x.init.consequent.left.property?.name === "length"
          && field(x.init.consequent.left.object).join(".") === field(items).join(".")));
        if (!fallback || !writes.some(c => named(c.arguments[0], fallback.id.name))
            || !writes.some(c => missing(c.arguments[0]?.test) && named(c.arguments[0].consequent.object, map.name))) continue;
        const api = snapshot.module(ref.declaration.path);
        const getter = unique(nodes(api.program, "CallExpression").filter(c => c.loc.start.line >= ref.declaration.startLine
          && c.loc.end.line <= ref.declaration.endLine && field(c.callee)[1] === "get" && c.arguments[0]?.type === "StringLiteral"));
        if (!getter || !/^\/[a-z0-9/-]{1,120}$/i.test(getter.arguments[0].value)) continue;
        const client = api.imports.get(field(getter.callee)[0]);
        const ui = child.imports.get(button);
        const dependency = (module, dep) => dep?.source?.startsWith(".") && JS_PATH.test(dep.source)
          ? posix.join(posix.dirname(module.path), dep.source) : null;
        const deps = [dependency(api, client), dependency(child, ui)];
        if (!deps.every(p => p && isRepositoryPath(p) && classification(p) === "PRODUCTION")) continue;
        const links = [{anchor:api.path,path:deps[0]}, {anchor:child.path,path:deps[1]}];
        if (deps.some(p => !(p in snapshot.files))) { proofs.push({links}); continue; }
        const transport = importedModule(snapshot, api, field(getter.callee)[0]);
        const control = importedModule(snapshot, child, button);
        if (!control || !transport) continue;
        const buttonRef = resolveExport(snapshot, control, ui.imported, []).declaration;
        const buttonFn = buttonRef && control.bindings.get(buttonRef.symbol)?.node;
        const click = buttonFn?.params?.[0]?.properties?.find(x => x.key?.name === "onClick")?.value?.name;
        if (!click || !nodes(buttonFn, "JSXOpeningElement").some(e => e.name.name === "button" && named(prop(e,"onClick"), click))) continue;
        const clientRef = resolveExport(snapshot, transport, client.imported, []).declaration;
        const create = clientRef && transport.bindings.get(clientRef.symbol)?.node;
        const base = create?.arguments?.[0]?.properties?.find(p => p.key?.name === "baseURL")?.value;
        const url = base?.type === "Identifier" ? transport.bindings.get(base.name)?.node : base;
        const literal = url?.operator === "||" ? url.right : url;
        if (literal?.type !== "StringLiteral" || field(create.callee)[1] !== "create") continue;
        const prefix = literal.value.match(/^(?:https?:\/\/[a-z0-9.:-]+)?(\/[a-z0-9/-]*)$/i)?.[1];
        if (!prefix) continue;
        proofs.push({route: prefix.replace(/\/$/, "") + getter.arguments[0].value, fields,
          collection: field(mapped.callee.object.left)[1], key, creator:evidence(snapshot,m,start.value.expression.name,creator),
          lookup: evidence(snapshot,m,ref.declaration.symbol,call), endpoint:ref.declaration,
          action: evidence(snapshot,child,component.symbol,conditional), control:buttonRef, client:clientRef,
          hydration:evidence(snapshot,m,handler,restore), selection:select,
          fallback:evidence(snapshot,m,fallback.id.name,fallback)});
      }
    }
  }
  return unique(proofs);
}

function propIfElement(node, name) {
  return node?.openingElement && prop(node.openingElement, name);
}

function projectComparison(input) {
  const base = createSnapshot(input.base);
  const head = createSnapshot(input.head);
  const files = [];
  for (const path of [...input.paths].sort()) {
    const before = project(base, path);
    const after = project(head, path);
    const unavailable = before.state === "INCOMPLETE" || after.state === "INCOMPLETE";
    const absentOnBothSides = before.state === "ABSENT" && after.state === "ABSENT";
    const changes = unavailable || absentOnBothSides ? [] : compareFacts(before.facts, after.facts);
    const unresolved = [...(before.facts ?? []), ...(after.facts ?? [])]
      .some((fact) => fact.details.reference != null && fact.details.reference.status !== "STATIC_REFERENCE");
    const ambiguous = changes.some(({ change }) => change === "AMBIGUOUS");
    const diagnostics = [];
    if (absentOnBothSides) diagnostics.push({ code: "NO_PRESENT_SIDE" });
    if (ambiguous) diagnostics.push({ code: "AMBIGUOUS_FACT_MATCH" });
    let flow;
    if (!unavailable && after.state === "PRESENT") {
      try { flow = flowProof(head, head.module(path), after.facts); }
      catch { diagnostics.push({ code: "FLOW_UNVERIFIED" }); }
    }
    files.push({ path, classification: classification(path), before, after, changes, diagnostics, flow,
      structuralStatus: unavailable || absentOnBothSides || ambiguous ? "INCOMPLETE" : "COMPLETE",
      referenceStatus: unavailable || unresolved ? "INCOMPLETE" : "COMPLETE" });
  }
  const structuralStatus = files.every((file) => file.structuralStatus === "COMPLETE") ? "COMPLETE" : "INCOMPLETE";
  const referenceStatus = files.every((file) => file.referenceStatus === "COMPLETE") ? "COMPLETE" : "INCOMPLETE";
  return { status: structuralStatus === "COMPLETE" && referenceStatus === "COMPLETE" ? "COMPLETE" : "INCOMPLETE",
    structuralStatus, referenceStatus, baseSha: base.sha, headSha: head.sha, files, diagnostics: [] };
}

export async function compareSources(input, { timeoutMs = MAX_RUN_MS } = {}) {
  // Snapshot SHAs and explicit nulls are supplied by the caller; this tool does not attest Git authority.
  const invalid = invalidInput(input);
  if (invalid) return incomplete(invalid);
  if (!Number.isInteger(timeoutMs) || timeoutMs < 1 || timeoutMs > MAX_RUN_MS) return incomplete("INVALID_TIME_BUDGET");
  return new Promise((resolve) => {
    let worker;
    try {
      worker = new Worker(new URL(import.meta.url), {
        workerData: { task: "compare-sources", input },
        env: {},
        execArgv: [],
        resourceLimits: { maxOldGenerationSizeMb: 128, maxYoungGenerationSizeMb: 32, stackSizeMb: 4 },
      });
    } catch {
      resolve(incomplete("PARSER_WORKER_UNAVAILABLE"));
      return;
    }
    const finish = (result) => {
      clearTimeout(timer);
      resolve(result);
    };
    const timer = setTimeout(() => {
      finish(incomplete("TIME_BUDGET_EXCEEDED"));
      void worker.terminate();
    }, timeoutMs);
    worker.once("message", finish);
    worker.once("error", () => finish(incomplete("PARSER_WORKER_FAILED")));
    worker.once("exit", () => finish(incomplete("PARSER_WORKER_STOPPED")));
  });
}

async function readComparison() {
  const chunks = [];
  let bytes = 0;
  for await (const chunk of process.stdin) {
    bytes += chunk.length;
    if (bytes > MAX_INPUT_BYTES) return incomplete("INPUT_BUDGET_EXCEEDED");
    chunks.push(chunk);
  }
  try {
    const text = new TextDecoder("utf-8", { fatal: true }).decode(Buffer.concat(chunks));
    return await compareSources(JSON.parse(text));
  } catch {
    return incomplete("INVALID_INPUT_JSON");
  }
}

if (import.meta.main && !isMainThread && workerData?.task === "compare-sources") {
  parentPort.postMessage(projectComparison(workerData.input));
} else if (import.meta.main && isMainThread) {
  process.stdout.write(`${JSON.stringify(await readComparison())}\n`);
}
