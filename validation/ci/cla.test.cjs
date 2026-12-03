const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const { readFileSync } = require('node:fs');
const path = require('node:path');
const { test } = require('node:test');

const root = path.resolve(__dirname, '../..');
const python = process.platform === 'win32' ? 'python' : 'python3';
const parsed = spawnSync(python, [
  '-X', 'utf8', '-B', '-c',
  'import json, sys, yaml; print(json.dumps(yaml.safe_load(sys.stdin)))'
], { input: read('.github/workflows/cla.yml'), encoding: 'utf8' });
assert.equal(parsed.status, 0, parsed.error?.message || parsed.stderr);

const workflow = JSON.parse(parsed.stdout);
const script = workflow.jobs.check.steps[0].with.script;
const AsyncFunction = Object.getPrototypeOf(async function () {}).constructor;
const runWorkflow = new AsyncFunction('github', 'context', 'core', script);
const acceptance = phraseFrom('CLA.md');
const marker = '<!-- pristinepage-cla-prompt -->';
const bot = { login: 'github-actions[bot]', type: 'Bot' };
const alice = { login: 'Alice', type: 'User' };
const bob = { login: 'Bob', type: 'User' };
const headSha = 'a'.repeat(40);
const baseUrl = 'https://github.com/example/scanner/blob/release/1.0)';

function read(relativePath) {
  return readFileSync(path.join(root, relativePath), 'utf8').replace(/\r\n/g, '\n');
}

function phraseFrom(relativePath) {
  const phrase = read(relativePath).match(/^```text\n([^\n]+)\n```$/m)?.[1];
  assert.ok(phrase, `Missing single-line acceptance phrase in ${relativePath}`);
  return phrase;
}

function fixture({ authors = [alice], commentWriteError } = {}) {
  const repo = { owner: 'example', repo: 'scanner' };
  const issue = { number: 42, pull_request: {} };
  const pr = { number: 42, user: alice, head: { sha: headSha }, base: { ref: 'release/1.0)' } };
  const commits = authors.map((author, index) => ({
    sha: String(index + 1).repeat(40),
    author,
    commit: { author: { email: 'synthetic-author' + '@' + 'example.invalid' } }
  }));
  const comments = [];
  const statuses = [];
  const warnings = [];
  const failures = [];
  const writes = [];
  const prLookups = [];
  const addComment = (user, body) => {
    const id = comments.length + 100;
    const comment = { id, user, body, html_url: `https://github.com/example/scanner/pull/42#issuecomment-${id}` };
    comments.push(comment);
    return comment;
  };
  const github = {
    paginate: (list, params) => list(params),
    rest: {
      pulls: {
        get: async (params) => {
          prLookups.push(params);
          assert.deepEqual(params, { ...repo, pull_number: 42 });
          return { data: pr };
        },
        listCommits: async (params) => {
          assert.deepEqual(params, { ...repo, pull_number: 42, per_page: 100 });
          return commits;
        }
      },
      issues: {
        listComments: async (params) => {
          assert.deepEqual(params, { ...repo, issue_number: 42, per_page: 100 });
          return [...comments];
        },
        createComment: async ({ body, ...params }) => {
          writes.push({ method: 'create', ...params });
          if (commentWriteError) throw commentWriteError;
          addComment(bot, body);
        },
        updateComment: async ({ body, ...params }) => {
          writes.push({ method: 'update', ...params });
          if (commentWriteError) throw commentWriteError;
          const comment = comments.find(({ id }) => id === params.comment_id);
          assert.equal(comment?.user, bot);
          comment.body = body;
        }
      },
      repos: { createCommitStatus: async (status) => statuses.push(status) }
    }
  };
  const core = {
    info() {},
    warning: (message) => warnings.push(message),
    setFailed: (message) => failures.push(message)
  };
  const run = (payload = { pull_request: pr }) =>
    runWorkflow(github, { repo, payload, serverUrl: 'https://github.com' }, core);
  return { addComment, comments, commits, failures, issue, prLookups, run, statuses, warnings, writes };
}

function assertStatus(state, status, description) {
  assert.deepEqual(status, {
    owner: 'example', repo: 'scanner', sha: headSha, state,
    context: 'CLA / contributor agreement', description, target_url: `${baseUrl}/CLA.md`
  });
}

test('YAML preserves the event, concurrency and pinned no-checkout safety contract', () => {
  assert.deepEqual(workflow.on, {
    pull_request_target: { types: ['opened', 'reopened', 'synchronize', 'edited', 'ready_for_review'] },
    issue_comment: { types: ['created', 'edited', 'deleted'] }
  });
  assert.deepEqual(workflow.permissions, {
    contents: 'read', issues: 'write', 'pull-requests': 'read', statuses: 'write'
  });
  assert.deepEqual(workflow.concurrency, {
    group: 'cla-${{ github.repository }}-${{ github.event.pull_request.number || github.event.issue.number }}',
    'cancel-in-progress': true
  });
  assert.deepEqual(Object.keys(workflow.jobs), ['check']);
  const { check } = workflow.jobs;
  assert.equal(check.if, "github.event_name == 'pull_request_target' || github.event.issue.pull_request != null");
  assert.equal(check.steps.length, 1);
  assert.equal(check.steps[0].uses, 'actions/github-script@3a2844b7e9c422d3c10d287c895573f7108da1b3');
  assert.deepEqual(Object.keys(check.steps[0].with), ['script']);
  assert.doesNotMatch(JSON.stringify(workflow), /actions\/checkout|\bsecrets\s*(?:\.|\[)|\bGH_TOKEN\b|"env":|"run":/);
  assert.doesNotMatch(script, /\$\{\{/);
});

test('github-script body passes node --check and matches the exact documented phrase', () => {
  const checked = spawnSync(process.execPath, ['--check'], {
    input: `async function check(github, context, core) {\n${script}\n}\n`, encoding: 'utf8'
  });
  assert.equal(checked.status, 0, checked.error?.message || checked.stderr);
  assert.equal(phraseFrom('CONTRIBUTING.md'), acceptance);
  assert.equal(script.match(/^\s*const acceptance = '([^'\n]+)';$/m)?.[1], acceptance);
});

test('the default PR template points to the signing instructions and has a contribution checklist', () => {
  const template = read('.github/pull_request_template.md');
  assert.match(template, /^## Contributor License Agreement$/m);
  assert.match(template, /\]\([^\s)]*\/CLA\.md(?:#[^\s)]*)?\)/);
  assert.match(template, /\]\([^\s)]*\/CONTRIBUTING\.md(?:#[^\s)]*)?\)/);
  assert.match(template, /post the exact acceptance phrase as a single plain-text line in the pull request discussion/i);
  assert.match(template, /the (?:discussion |acceptance )?comment is (?:your|the) signature/i);
  for (const item of [/acceptance phrase/i, /focused/i, /tests/i, /third-party material/i, /secrets.*private data/i]) {
    assert.ok(template.split('\n').some((line) => line.startsWith('- [ ] ') && item.test(line)), `Missing checklist item: ${item}`);
  }
  assert.doesNotMatch(template, /<!--|\b(?:TODO|TBD|FIXME)\b|<<[^>]+>>|{{[^}]+}}/);
});

test('missing contributors get one copyable prompt with base-ref documentation links', async () => {
  const f = fixture({ authors: [alice, bob] });
  f.addComment(alice, `> ${acceptance}\n\`${acceptance}\``);
  f.addComment(bot, acceptance);
  f.addComment({ login: 'Other', type: 'User' }, acceptance);
  await f.run();
  assert.deepEqual(f.writes, [{ method: 'create', owner: 'example', repo: 'scanner', issue_number: 42 }]);
  const prompt = f.comments.at(-1);
  assert.equal(prompt.user, bot);
  assert.ok(prompt.body.startsWith(`${marker}\n`));
  assert.match(prompt.body, /Missing acceptance from: @Alice, @Bob/);
  assert.ok(prompt.body.includes(`[CLA.md](<${baseUrl}/CLA.md>)`));
  assert.ok(prompt.body.includes(`[CONTRIBUTING.md](<${baseUrl}/CONTRIBUTING.md>)`));
  assert.match(prompt.body, /using the GitHub account that authors the contribution/i);
  assert.ok(prompt.body.includes(`\n\`\`\`text\n${acceptance}\n\`\`\``));
  const description = 'CLA check failed: missing acceptance from @Alice, @Bob. See CONTRIBUTING.md.';
  assertStatus('failure', f.statuses[0], description);
  assert.deepEqual(f.failures, [description]);
});

test('unlinked commit authors are identified without copying their email addresses', async () => {
  const f = fixture({ authors: [alice, null] });
  f.addComment(alice, acceptance);
  await f.run();
  const prompt = f.comments.at(-1).body;
  assert.match(prompt, /unlinked commit-author emails/i);
  assert.ok(prompt.includes('`222222222222`'));
  assert.ok(!prompt.includes(f.commits[1].commit.author.email));
  assertStatus('failure', f.statuses[0], 'CLA check failed: 1 unlinked commit author(s). See CONTRIBUTING.md.');
});

test('the same bot-owned comment follows missing, accepted and deleted signatures', async () => {
  const f = fixture({ authors: [alice, bob] });
  const spoof = f.addComment(alice, `${marker}\nUnrelated contributor comment`);
  await f.run();
  const prompt = f.comments.at(-1);
  await f.run();
  assert.equal(f.writes.length, 1);

  f.addComment(alice, `Extra context\r\n  ${acceptance}  \r\n`);
  await f.run({ issue: f.issue });
  assert.match(prompt.body, /Missing acceptance from: @Bob/);
  assert.doesNotMatch(prompt.body, /@Alice/);

  const bobsSignature = f.addComment(bob, acceptance);
  await f.run({ issue: f.issue });
  assert.ok(prompt.body.startsWith(`${marker}\n`));
  assert.match(prompt.body, /all required contributors.*accepted/i);
  assert.ok(!prompt.body.includes(acceptance));
  assertStatus('success', f.statuses.at(-1), 'All 2 required contributor(s) accepted CLA version 1.0.');

  await f.run({ issue: f.issue });
  assert.equal(f.writes.length, 3);
  f.comments.splice(f.comments.indexOf(bobsSignature), 1);
  await f.run({ issue: f.issue });
  assert.match(prompt.body, /Missing acceptance from: @Bob/);
  assert.deepEqual(f.writes.slice(1), Array.from({ length: 3 }, () => ({
    method: 'update', owner: 'example', repo: 'scanner', comment_id: prompt.id
  })));
  assert.equal(spoof.body, `${marker}\nUnrelated contributor comment`);
  assert.equal(f.comments.filter((comment) => comment.user === bot).length, 1);
});

test('already accepted PRs without an earlier prompt are left quiet', async () => {
  const f = fixture();
  f.addComment(alice, acceptance);
  await f.run();
  assert.deepEqual(f.writes, []);
  assert.deepEqual(f.failures, []);
  assertStatus('success', f.statuses[0], 'All 1 required contributor(s) accepted CLA version 1.0.');
});

test('comment create and update failures warn without suppressing the authoritative status', async () => {
  const commentWriteError = new Error('API error response must not be echoed');
  const missing = fixture({ commentWriteError });
  await missing.run();
  assert.equal(missing.writes[0]?.method, 'create');
  assertStatus('failure', missing.statuses[0], 'CLA check failed: missing acceptance from @Alice. See CONTRIBUTING.md.');
  assert.equal(missing.failures.length, 1);
  assert.ok(missing.warnings.some((warning) => /could not update the CLA prompt/i.test(warning)));

  const accepted = fixture({ commentWriteError });
  accepted.addComment(bot, `${marker}\nPrevious prompt`);
  accepted.addComment(alice, acceptance);
  await accepted.run();
  assert.equal(accepted.writes[0]?.method, 'update');
  assertStatus('success', accepted.statuses[0], 'All 1 required contributor(s) accepted CLA version 1.0.');
  assert.deepEqual(accepted.failures, []);
  assert.ok(accepted.warnings.some((warning) => /could not update the CLA prompt/i.test(warning)));
  assert.ok(![...missing.warnings, ...accepted.warnings].join('\n').includes(commentWriteError.message));
});

test('ordinary issue comments never look up a PR or write to GitHub', async () => {
  const f = fixture();
  await f.run({ issue: { number: 42 } });
  assert.deepEqual(f.prLookups, []);
  assert.deepEqual(f.writes, []);
  assert.deepEqual(f.statuses, []);
});
