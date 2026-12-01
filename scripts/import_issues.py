#!/usr/bin/env python3
"""Preview by default. Apply only with --apply and explicit --repo OWNER/REPO."""
import argparse, json, subprocess, re
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('--repo', required=True)
parser.add_argument('--a', help='GitHub login for Agent Engine')
parser.add_argument('--b', help='GitHub login for Agent Platform')
parser.add_argument('--apply', action='store_true')
args = parser.parse_args()
if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', args.repo):
    parser.error('Use OWNER/REPO')
issues = json.loads((Path(__file__).resolve().parents[1] / 'docs/issues.json').read_text(encoding='utf-8'))
weeks = ['Vertical slice', 'Core and channels', 'Memory and queue', 'Integrations', 'Release and defense']
def milestone(w):
    return f'Dec {w+1} - {weeks[w-1]}'
def gh(*cmd):
    return subprocess.check_output(['gh', *cmd], text=True, encoding='utf-8').strip()
def labels(i):
    return [f"owner:{i['owner']}", f"prio:{i['priority']}", *['rubric:'+r for r in i['rubric']]]
if not args.apply:
    print(f'PREVIEW for {args.repo}: {len(issues)} issues (no writes)')
    for i in issues:
        print(f"[{i['key']}] {i['title']} | {milestone(i['week'])} | {', '.join(labels(i))}")
    raise SystemExit(0)
gh('auth', 'status')
# Refuse to mutate until the selected repository is confirmed accessible.
gh('repo', 'view', args.repo, '--json', 'nameWithOwner')
for name in sorted({l for i in issues for l in labels(i)}):
    color = '0052cc' if name.startswith('rubric:') else ('bfdadc' if name.startswith('owner:') else 'd93f0b')
    gh('label', 'create', name, '--repo', args.repo, '--color', color, '--force')
endpoint = f'repos/{args.repo}/milestones'
existing_ms = set(gh('api', '--paginate', endpoint+'?state=all&per_page=100', '--jq', '.[].title').splitlines())
for w in range(1,6):
    if milestone(w) not in existing_ms:
        gh('api', '--method', 'POST', endpoint, '-f', 'title='+milestone(w))
existing = gh('api', '--paginate', f'repos/{args.repo}/issues?state=all&per_page=100', '--jq', '.[] | select(.pull_request == null) | .title').splitlines()
keys = {m.group(1) for title in existing if (m := re.match(r'^\[([^]]+)\]', title))}
for i in issues:
    key = i['key']
    if key in keys:
        print('SKIP', key)
        continue
    body = '\n'.join([f"Owner: {i['owner']} | Estimate: {i['hours']}h | Priority: {i['priority']}", '', 'Depends on: '+(', '.join(i['depends']) or 'none'), '', '## Acceptance criteria', *['- [ ] '+x for x in i['acceptance']], '', '## Evidence', 'Add test and demo links before closing.'])
    cmd = ['issue','create','--repo',args.repo,'--title',f"[{key}] {i['title']}",'--body',body,'--milestone',milestone(i['week'])]
    for label in labels(i):
        cmd += ['--label', label]
    user = args.a if i['owner']=='A' else args.b
    if user:
        cmd += ['--assignee', user]
    print(gh(*cmd), flush=True)
    keys.add(key)
