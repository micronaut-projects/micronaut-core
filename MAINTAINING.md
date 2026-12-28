# Micronaut module maintenance tasks

## Triage incoming issues

New issues need to be categorized. At least with one of the following labels:

* `type: bug`: when something is not working as designed.
* `type: improvement`: a minor improvement over an existing feature.
* `type: enhancement`: a completely new feature.
* `type: docs`: documentation change.

There are other labels that are useful for changelog generation:

* `type: breaking`.
* `type: deprecated`.
* `type: removed`.

Issues with the above labels will show up in their own section in the changelog.

The Cliponaut GitHub app sets the `type:` label of each new issue, and again when
its title or description is edited, with TypeSafe's Jev and the `[issues]` rules of `.github/risk-tiers.global.toml`.
It sets a label only when Jev is at least 60% sure, never sets `type: breaking`, and keeps a `type:` label that a person
added: to correct the type, relabel the issue. Bots' issues are skipped. To label older issues, run
`.github/scripts/risk-tier.py backfill`: it classifies the newest open issues without a `type:` label, `--limit` at a
time, and its summary gives the `--after` value that continues past the last issue it looked at.

Nobody is assigned automatically: people triage issues as before. The agents start work on an issue opened by someone
who is not a maintainer (an owner, organisation member or collaborator) only once a maintainer adds
`status: acknowledged`. Maintainers' issues need no acknowledgement.

Sometimes, before accepting bugs, we need to ask more information to the requester, or need to validate ourselves that it
is actually a bug. There are some labels to help with these situations:

* `status: awaiting feedback`: used to mark that we are waiting for more information to the user.
* `status: awaiting validation`: we need to validate ourselves that it is actually an issue.
* `status: awaiting third-party`: the issue is blocked by another bug in a third-party library

Note that when the blockers are cleared, the awaiting labels need to be manually removed. There are some other labels
around this:

* `status: validated`: the issue is ready to be being worked on.
* `status: acknowledged`: a maintainer accepted the issue for work, before it is validated.
* `status: in progress`: (could be removed, we assign issues to mark them being worked on)

There are sometimes where we are not sure whether we want or can solve an issue. The labels about this are:

* `status: under consideration`: the issue is being considered, but has not been accepted yet.
* `status: future consideration`: we won't fix it now (because either we can't or we don't want to), but this can be
  revisited in the future.
* `status: next major version`: it is a breaking change and therefore needs to be implemented in the next major version.

There are also a bunch of `relates-to` labels that can be used to further categorize issues. This is helpful in projects
with a lot of issues, or projects where different people work on different parts or modules.

The shared labels, with their colours and descriptions, are defined in `.github/labels.json` of the template repo
and applied to every repo by the nightly org sync (see "Org sync" below). If you want new labels:

* If they can be beneficial to several repos, send a pull request that adds them to `.github/labels.json`.
* If they are repo-specific, just go ahead and create them with the GitHub UI.

Finally, issues (especially bugs) should be prioritized with either `priority: high`, `priority: medium` or
`priority: low`. Checkout the
[Issue Priority Labels](https://github.com/micronaut-projects/micronaut-core/wiki/Issue-Priority-Labels) document for
guidelines about when to use each of them.

## Review pull requests

Pull requests, regardless of whether they are created by internal or external contributors, should meet the following
criteria:

* All the GitHub checks are passing (CLA signed and builds passing).
* Code has a minimum quality, it uses the Micronaut APIs correctly, doesn't contain bad smells, etc. Essentially, the
  type of things you would review in every other software project.
* Contains tests.
* Includes documentation.
* If it closes any issues,
  [they should be linked](https://docs.github.com/en/free-pro-team@latest/github/managing-your-work-on-github/linking-a-pull-request-to-an-issue)
  either using closing keywords, or manually.

Regarding the target branch, backwards-compatible bug fixes and improvements typically target the default branch,
backwards-compatible enhancements target the next minor version branch, and breaking changes target the next major version
branch. Check the
[Micronaut Module Versioning](https://github.com/micronaut-projects/micronaut-core/wiki/Micronaut-Module-Versioning)
document for more information.

Before merging pull requests, it is really important to ensure they target the correct branch, so that in the next
patch/minor release we don't leak breaking changes. Check the
[Micronaut Module Branch Naming](https://github.com/micronaut-projects/micronaut-core/wiki/Micronaut-Module-Branch-Naming)
document for more information.

Note that
[Micronaut Core and Starter](https://github.com/micronaut-projects/micronaut-core/wiki/Micronaut-Core-and-Starter-Branching-Strategy)
follow a slightly different strategy.

### Risk tiers and AI disclosure

The pull request template (`.github/PULL_REQUEST_TEMPLATE.md`) asks for a short description in fixed sections: what
changed, why, how to test, screenshots where they apply, and a three-item checklist (tests, documentation, target
branch). Sections that do not apply are deleted, and tool footers such as "Generated with ..." are left out, since the
declaration records AI use. The synced `.claude/settings.json` turns off Claude Code's pull request footer and the session
link in commits, and keeps its `Co-Authored-By` commit trailer. Footers that other tools or Claude's cloud sessions add
are tolerated: no check fails on them.

Every pull request declares four values in the "Review declaration" table of the template, one row per field, so
that workflows and the AI reviewer can read them back:

| Field                       | Value                              |
|-----------------------------|------------------------------------|
| **AI use**                  | none / assisted / agent-generated  |
| **AI tool**                 | tool name, or n/a                  |
| **Risk tier**               | T0 / T1 / T2                       |
| **API or behaviour change** | yes / no                           |

A row that still lists several options, or is missing, counts as not declared.

* **AI use**: `none` when no AI tool wrote any part of the change; `assisted` when a person wrote it with AI help
  (completion, chat, review suggestions); `agent-generated` when an agent wrote most of it and a person reviewed it.
  The pull request gets the matching `ai-use: none`, `ai-use: assisted` or `ai-use: agent-generated` label.
* **AI tool**: for example Claude Code, Codex or Copilot.
* **Risk tier**, which decides how much human review a pull request needs:
  * `T0`: build, docs, tests and synced files. Nothing published changes.
  * `T1`: internal module code.
  * `T2`: public API, a change of default behaviour, or anything labelled `type: breaking`, plus the sensitive areas
    each repository names in its own rules, such as dependency injection and HTTP in micronaut-core.

  The Cliponaut GitHub app classifies every pull request, from webhooks, with
  [TypeSafe's Jev model](https://docs.typesafe.ai) and sets a `risk-tier: T0`, `risk-tier: T1` or `risk-tier: T2`
  label. Jev gets the title, description, labels, changed file names with their line counts, the changed lines of
  main source files (T2 paths first, up to about 15k tokens; tests, docs and build files are left out) and the T2
  paths. It picks a tier against the tier descriptions of the rules below, with a probability per tier, and the
  workflow takes the highest tier that reaches `round_up_at`, so an unsure answer rounds up. Jev also answers whether
  the diff changes public API, as the rules define it, and whether it breaks users. Either at `diff_t2_at` or more
  makes the pull request T2, and these answers never lower a tier. They are an early warning: the build's binary
  compatibility check stays the definitive test for binary breaks. There is no separate risk-tier check: the
  label is the classification of record. The review policy's summary says why the pull request got its tier (the
  model version, the rule files and the tier that path rules alone give). A declared tier lower than the classified one
  never fails anything: the classified tier applies, and the app says so in a comment on the pull request. When the
  latest commit cannot be classified, because Jev cannot be reached, the `TYPESAFE_API_KEY` organisation secret is
  missing or the rules are invalid, the `required-reviews` status stays pending and says why, with the details in a
  comment: it never guesses a tier. It also waits until the latest commit has been classified.

  Draft pull requests are not classified: the app skips them and runs when a pull request is marked ready for
  review. Bots are never sent to Jev. A Renovate pull request gets the tier of the update it makes, read from the update
  table in its description: patch, digest and pin updates are T0, minor T1 and major T2, and a grouped pull request
  takes the highest of its updates (`[bots.renovate] update_tiers`). Any other bot, such as micronaut-build's files
  sync or a GitHub App, gets the tier of the path rules alone. Jev is asked once per run, with all its questions in one
  request, and not again while the title, the description and the set of changed files stay the same: its last answer
  is kept by the app, so a push that only edits files the pull request already changed reuses it. After a
  push the app waits `debounce_seconds` (3 minutes by default, 0 turns it off) before asking Jev, and a newer push
  cancels the wait, so a burst of pushes costs one call. `review-policy` stays pending during the wait.

  The rules are in two TOML files with the same format:

  * `.github/risk-tiers.global.toml`, the rules for every repository. It lives only in this template and is not
    synced: the workflow fetches it from this repository's `master` on every run, so a merged change applies
    everywhere at once, and classification fails if it cannot be fetched.
  * `.github/risk-tiers.toml`, optional and kept in each repository, never synced. Its values overwrite the global
    ones: tables merge key by key, and any other value it sets, lists included, replaces the global one. A repository
    that sets `[tiers.T0] paths`, for example, must list every T0 glob it wants.

  Each tier has a `description`, which is what Jev reads, so classification is tuned by editing text. `paths` globs
  (gitignore-style) give each file a tier hint, T2 first, then T1, then T0, else `default_tier`. Changes under a T2
  path, or a pull request with one of the T2 `labels` (`type: breaking` by default) or "API or behaviour change: yes",
  are T2 whatever Jev answers. For example, micronaut-core could have:

  ```toml
  [tiers.T2]
  description = """Public API, dependency injection, annotation processing, HTTP, a change of default behaviour, or \
  anything breaking."""
  paths = ["inject/src/main/**", "core-processor/src/main/**", "http*/src/main/**"]
  ```

  Some paths are T2 in every repository, for people and bots alike: the tier rules and classifier
  (`.github/risk-tiers.global.toml`, `.github/risk-tiers.toml`, `.github/scripts/risk-tier.py`,
  `.github/workflows/risk-tier.yml`), and what CI, releases and the build run (`.github/workflows/**`,
  `.github/actions/**`, `.github/scripts/**`, `CODEOWNERS` in any of its three places, `buildSrc/**`, `gradle/wrapper/**`, `gradlew*`,
  `settings.gradle*`). No rules file can remove them, and a pull request's own copies of these files never classify
  it: the app runs the template's script, at a commit it pins, and the template's global rules. Renovate updates to GitHub Actions
  are therefore T2. The one exception is a Renovate update whose only change to these paths replaces the services.gradle.org
  `distributionUrl` in `gradle-wrapper.properties` (and at most its checksum): it takes the tier of the update the two
  Gradle versions make (stable releases only, never a downgrade), so a patch release of Gradle is T0. A wrapper change by anyone else, any other line, or a change
  to the wrapper JAR or `gradlew*` stays T2.

  Jev can raise the tier the path rules give, but not lower it: main sources stay at least T1 whatever it answers.
  Anyone who can label may relabel a pull request to a higher tier. Only people with write access may relabel it
  lower, and never below the T2 floor of the AI reviewer's tier (below) when it touches those paths.

  Prefer `src/main` globs over whole module directories, since a test change under a T2 path also becomes T2.
  `python3 .github/scripts/risk-tier.py replay <owner/repo> --since <date>` classifies past pull requests without
  labelling them (pass `--repository-rules` for a rules file that is not checked out), and `--rules-only` uses the
  path rules instead of Jev, to compare.

  The path rules and Jev only give a provisional tier. The AI reviewer, which reads the whole diff, sets the final
  one: when it approves a commit, its review carries the tier it assessed (an `<!-- ai-risk-tier: T0; reason: ... -->`
  marker the Cliponaut app writes), and the app reclassifies the pull request with it, up or down, before the review
  policy asks anyone. It never goes below a floor:

  * T2 for the tier rules and classifier, `.github/workflows/**`, `.github/actions/**`, `.github/scripts/**`,
    `CODEOWNERS`, `.github/renovate-global.json`, `gradle/wrapper/**` and `gradlew*`, for a T2 label such as
    `type: breaking`, and for "API or behaviour change: yes";
  * T1 for the repository's own T2 `paths` and the paths of `[[review.owners]]`, so a maintainer still approves, and
    for authors without write access;
  * T0 otherwise, `buildSrc/**` and `settings.gradle*` included. T0 auto-merge still skips those files, so a person
    merges such a pull request.

  The assessment holds only while the AI reviewer's last verdict approves the head commit: a change request, a dismissed
  approval or a push with new changes brings back the provisional tier until the next approval. The `review-policy`
  check says who changed the tier, from what, and why. A maintainer's relabel still wins over the AI reviewer's tier. The
  workflow keeps any `risk-tier:` or `ai-use:` label that someone else added and only replaces its own.

  The same Jev request also picks the pull request's `type:` label, so typing costs no extra call. Jev chooses
  among the `[types.criteria]` of the global rules (`bug`, `improvement`, `enhancement`, `docs`,
  `dependency-upgrade` and `task`), and the workflow sets the label only when that choice reaches
  `[types] min_probability` (60%): an unsure answer leaves no `type:` label. `type: breaking` is never a choice,
  since it makes a pull request T2; maintainers set it. The question is left out while the pull request has a
  `type:` label that someone else added, and that label then wins: the workflow removes its own. Renovate pull
  requests get `type: dependency-upgrade` without Jev, and other bots no type. A reused answer from before the type
  question existed leaves the `type:` labels as they are.
* **API or behaviour change**: `yes` when public API or user-visible behaviour changes. `yes` means T2.

Every pull request gets an AI review before human review. The AI reviewer
comments, requests changes, and approves pull requests it finds nothing blocking in. Its approval is enough only for
T0 (see below); T1 and T2 still need a maintainer.

### Review policy

The review policy says whether a pull request has the reviews its tier needs. The Cliponaut app reports it after the
labels are set, and again on every review, push and finished check, as the `required-reviews` commit status (older
versions of the app posted it as the `review-policy` check run). While the policy is not met the status is pending,
with what it waits for as its one line, such as "T1 needs one approval from a maintainer", so it blocks the merge
without reading as failed or running CI. The full explanation, including why the pull request got its tier, is in the
script's summary; where a person should read something, such as a declared tier below the classified one or a
classification that failed, the app keeps one comment on the pull request and links the status to it:

* T0: no person's review. The AI reviewer's approval is enough, and in the repos of the T0 auto-merge pilot the pull
  request merges itself (see below). When the AI reviewer only comments or asks for changes, a maintainer's approval
  takes its place.
* T1: one approval from a maintainer.
* T2: one approval from a maintainer and, for each changed file that the repo's owners assign (see below), an approval
  from one of its owners. Repos without owners need any maintainer.

Every tier also waits for the AI review: a review by one of `[review] ai_reviewers` on the latest commit, with
any verdict. Its last approval or change request counts, so its replies in review threads do not take it back. A review
of an earlier commit still counts while the pull request makes exactly the same changes, as after a clean merge of a
base branch that did not touch the pull request's files, which the AI reviewer does not review again. If it does not
review a new push, mention it on the pull request. When the AI reviewer declines a commit, completing its check as
neutral with no review (as it does for a change too large to review), a maintainer's approval stands in for the AI pass
in every tier, T0 included, and the pull request never merges on its own. The AI reviewer's change requests never block T1 or T2, since a person reviews those anyway. Pull requests
by bots, which the AI reviewer skips, need no AI pass. `require_ai_pass = false` in a repo's rules turns this off.

The AI reviewer cannot review the pull requests it opens itself, such as the Engineer agent's fixes. On those, its
check run on the head commit, named in `[review] ai_checks` ("AI review"), is its verdict: success counts as its
approval, so a T0 one needs no person and may merge on its own; failure blocks every tier until a new push passes it.
T1 and T2 still need their maintainer or code owner. The check must name that pull request alone: when another open
pull request shares its head commit, a maintainer's approval stands in for it. The AI reviewer submits a
comment-only review with its findings after the check finishes, and that review re-runs `review-policy`, which then
reads the verdict.

Pull requests by the accounts in `[review] skip_authors` (micronaut-build, and the Cliponaut App on its `sync-files-`
branches, written `cliponaut[bot]:sync-files-`, while the head commit is its own and signed by GitHub) need no review
at all: the files sync pull requests they open carry
changes that were reviewed in the template. The check passes for them and requests nobody,
whatever their tier, unless a maintainer has requested changes. Their tier label is still set.

Pull requests labelled with one of `[review] skip_ai_labels` (`type: merge-up`) skip the AI review: Cliponaut's routes
exclude the label, and the check does not wait for its pass. They still need the people's reviews their tier asks for.
Add the label when you open a merge-up, so the AI reviewer never starts on it.

A maintainer is anyone with write access to the repo, as GitHub reports it; when GitHub cannot say, the approval does
not count. A change
request from a maintainer blocks every tier until it is dismissed or followed by an approval.

People are asked last, so that nobody is notified about a pull request that is not ready for them. Nobody requests
reviewers by hand, maintainers included: a manual request skips this wait, and the check then asks nobody else. The review-policy
check asks once every check on the head commit has passed (CI, Sonar's quality gate and the CLA included; the
`review-policy` check aside), the checks the branch requires have reported, and, on pull requests from branches of the
repo, the checks in `[review] wait_for_checks` (Sonar, which reports after CI) have too, and the AI review of that
commit is in without a change request (on the AI reviewer's own pull requests, once its check passed). The check runs
on pull request events and reviews, so a pull request whose last check passes after those is asked on its next event.
T0 asks nobody. On a T2 pull
request whose changed files have owners, it asks every owner of each file group that has not approved yet, unless one
of them has been asked or has reviewed already; the author is never asked, and files the author owns alone need any
maintainer. Otherwise, when no maintainer has been asked or has reviewed, it
asks the `[review] team` (micronaut-projects/reviewers), whose GitHub auto-assignment picks one member by load, never
the author. A new push that breaks a check does not take a request back.

The owners of a repo's T2 areas are listed in its `.github/risk-tiers.toml`, in the order CODEOWNERS would use (the last
matching entry wins):

```toml
[[review.owners]]
paths = ["inject/src/main/**", "core-processor/src/main/**"]
owners = ["graemerocher", "dstepanov"]
```

Do not use `CODEOWNERS` for this: GitHub asks code owners as soon as a pull request opens or leaves draft, before CI or
the AI review. A repo with no `[[review.owners]]` still reads its `CODEOWNERS`, while it moves. Only T2 areas get owners,
so that the team spreads the rest, and owners are people, not teams. On a T2 pull request, the check notes changed
files under the repo's T2 paths that have no owner.

The global rules set `enforce = true` under `[review]`, so every repo enforces the policy. A repo that sets
`enforce = false` in its `.github/risk-tiers.toml` gets a check that only reports what it would need, passes, and
requests no one.

Where the policy is enforced, the check also takes back review requests that came too early: from people who have not
reviewed the pull request yet (and team requests while nobody has), as long as the AI reviewer has given no verdict yet
or asked for changes, a check on the head commit failed, or the pull request is a draft, unless the AI reviewer could not finish its review of that draft, which keeps its
request (see below). It asks again once the pull request is ready for people. Checks still running, or an AI pass still to come on a newer push, take nothing back.

An approval stays valid after later pushes, as with GitHub's own review rules. The rulesets require the check from the
Cliponaut app, so a workflow job of the same name in a pull request does not count. Pull requests opened before the
move get the check on their next push, review or finished check.

External contributors do not have to fill in the declaration. If it is left empty, the AI reviewer asks once and sets the
tier itself, and the pull request is not blocked on the AI use field.

#### Draft-first AI review

Runners are the scarce resource, so pull requests iterate on the AI review as drafts, where CI does not run:

1. The author opens a draft. Java CI and the vulnerability audit skip drafts, so a draft takes no runner.
2. The Cliponaut app reviews every push to a draft straight away, without waiting for CI. Findings are fixed on the
   draft, at no CI cost.
3. When its review approves the head commit and the pull request targets a release branch (`master`, `main` or
   `x.y.x`), the app marks it ready for review. That starts CI and the risk-tier classification, which takes the tier
   from the AI review.
4. Once every check passed, the review policy asks people, as above. The app never converts a pull request back to
   draft; later pushes run CI and get an incremental AI review.

Pull requests opened ready for review keep the earlier order: CI first, then the AI review, then people.

In a stack, Java CI builds only the lowest unmerged pull request, which targets the stack's base, and the top one,
which carries all the changes; the ones in between skip it, so restacking 40 pull requests builds two. The app marks a
stacked draft ready only once it targets a release branch: when the one below merges, GitHub retargets it, the app
marks it ready if its review approved the head, and CI runs. Merge a stack one pull request at a time from the bottom,
waiting after each merge for the next one's build. Merge several at once only up to the top of the stack, once its build
passed: a pull request in the middle never builds, even when marked ready. Mark a pull request ready yourself to build it earlier, and whenever the app does not review it, such
as a merge-up pull request. When the app's review of a draft could not finish (its review budget was used, or every
run failed), the review policy asks the reviewers team, or the T2 owners, at once, without waiting for CI. The draft
stays a draft until its author or a reviewer marks it ready.

#### T0 auto-merge

When a pull request's checks finish, the Cliponaut app merges it if it is a T0 pull request of a repo that
`[automerge] repositories` in `.github/risk-tiers.global.toml` lists, by name or shell-style pattern: `"*"`, every
repo of the organisation. Only the template's list counts, so a repo cannot change it. A pull request merges, squashed, when:

* its only tier label is `risk-tier: T0`, added by the Cliponaut app's classification or by a maintainer other than the author, and
  it is not a draft;
* its author has write access and is not a bot (Renovate and the files sync merge their own pull requests), or it is
  one of `[review] ai_reviewers`, opened by an agent;
* it changes nothing on the fixed T2 paths, such as workflows, the build scripts or the tier rules;
* nobody but the author has requested changes;
* the AI reviewer's last verdict, by one of `[review] ai_reviewers`, approves its head commit, or an earlier commit
  with exactly the same changes. A comment is not an approval, and a push after the approval waits for a new one. On
  the AI reviewer's own pull requests, its `[review] ai_checks` check run on the head commit succeeded instead;
* the `required-reviews` status set by the Cliponaut app is success (on a commit without it, from before the app posted
  it, the app's `review-policy` check run succeeded instead; skipped or neutral is not enough), the checks that the branch's rulesets or
  classic protection require passed, each from the app they name, and every other check and commit status on the head
  commit passed. The checks are read again just before merging.

It reads the pull request and its reviews again just before merging, and waits for the next event if anything changed.
When it cannot read a permission or a check, it leaves the pull request open. To stop it in a repo, remove the repo
from the list, or have a maintainer relabel the pull request. `.github/scripts/risk-tier.py automerge --dry-run` shows
what it would merge.

#### KPI 2

KPI 2 is the share of merged pull requests where people found a correctness defect after the AI pass. Its target, 7%,
decides when T1 can go AI-only. Every Monday, `kpi-report.yml` in the template measures the week before, for every
public repo (private ones stay out of the public report and away from Jev): for each merged pull request that a bot did not open and that one of `[review] ai_reviewers` reviewed, Jev reads
the AI reviewer's comments and the comments people made after its first review, in reviews, review threads and the
conversation, each with its time. It counts the pull request when they point out a correctness defect that no AI
comment made before them had raised, with a probability of at least `[kpi] correctness_at`.
Pull requests with no comments after the AI pass count as no finding, without asking Jev. The job summary has the
share overall and per tier, and the pull requests it counted, so that a maintainer can check them. Run it by hand for
other dates, or locally with `risk-tier.py kpi2 --since ... --until ... --no-jev` to count the pull requests that would need classifying, with no share.

### Automated pull requests

#### Dependency upgrades

All Micronaut repos have 2 dependency upgrade checking mechanism:

1. Renovate: it has the advantage that it performs dependency upgrades not only on build dependencies, but also on
   GitHub Actions workflows. On the other hand, its biggest downside is that it's unable to find newer versions for
   those defined in `gradle.properties`. It will also send different PRs for the same version upgrade if the artifact ID
   is different. To keep that down, the shared rules group Gradle and Maven updates by kind: one
   pull request for all patch updates, which Renovate merges itself once every check on it has passed (`platformAutomerge`
   is off, so a repository without required checks never merges before CI), and one pull request per Maven group
   ID for minor updates, so unrelated libraries never ship together. Those need a maintainer's review. Patch updates
   of 0.x versions go with the minor updates of their group ID. Major updates are also grouped per group ID, in pull
   requests separate from the minor ones, since a library family usually has to move to a new major at once.
   Micronaut modules keep their own group, and so do GitHub Actions.

   The rules live in `.github/renovate-global.json`, only in this template and never synced. The synced
   `.github/renovate.json` only extends it (`local>micronaut-projects/micronaut-project-template//.github/renovate-global`),
   and Renovate reads the template's `master` on every run, so a merged change reaches every repository at its next
   Renovate run. A repository that needs more keeps the `extends` line, adds its own settings after it, and keeps a
   `.github/renovate.json.lock` beside the file so the sync leaves it alone. Its `packageRules` come after the shared
   ones and win where both match, and its other settings replace the shared values, while later changes to the shared
   rules still reach it. Repositories outside the files sync can use the same one-line file. Changes to the shared
   rules are T2.

2. To overcome those disadvantages, we have our own dependency upgrade solution based on the
   [Gradle Use Latest Versions Plugin](https://github.com/patrikerdes/gradle-use-latest-versions-plugin). It runs daily
   during weekdays.

The consequence of having both approaches in place is that we get multiple dependency upgrade PRs: one created by
`micronaut-build` via our automation, and one or many (one per dependency) created by Renovate. When merging those, it
is better to prefer the `micronaut-build` ones, if possible, for 2 reasons: a) they attempt to upgrade multiple dependencies
in a single PR, which creates less noise in the Git history; b) Once you merge that, Renovate will react and automatically
close its own PRs if the dependency is up-to-date.

When an upgrade to a new version arrives, we need to be careful when merging, so that we don't introduce an
unnecessary upgrade burden on our users. Read the
[Module Upgrade Strategy](https://github.com/micronaut-projects/micronaut-core/wiki/Module-Upgrade-Strategy) for more
information.

Note that if a new version arrives, and we are not ready yet to do the upgrade, you need to
[pin the old version](https://github.com/micronaut-projects/micronaut-build/#configuration-options), because otherwise,
Renovate and our workflow will keep sending PRs. You should also create an issue to upgrade so that it's not forgotten.

#### Files sync

We have a [template repo](https://github.com/micronaut-projects/micronaut-project-template) that we use as the single
source of truth for certain files. It is used as a template to create new repos, and changes to certain files in the
template repo will get propagated automatically to every repository listed in `.github/files-sync.json`, the only list
of the repositories, files and removals. Every night the Cliponaut app compares each repository's default branch with
the template and, where files differ, opens or updates one "Update common files" pull request from a `sync-files-`
branch (and closes it once nothing differs). The app merges it once its required checks pass; it needs no review. Add
a repository created from the template to the manifest's `repositories` by its full name. The files propagated are:

* Workflow files (`.github/workflows/*`), except those in the manifest's `workflows.exclude`:
  * `central-sync.yml`.
  * `graalvm-dev.yml`.
  * `graalvm-latest.yml`. Java CI (`gradle.yml`) calls it after its build job passes, so a repository that keeps its own
    `gradle.yml` must add the `native` job itself.
  * `gradle.yml`.
  * `publish-snapshot.yml`.
  * `release.yml`.
  * `sonatype.yml`.

* Renovate configuration (`.github/renovate.json`), which extends the template's shared rules.
* Claude Code project settings (`.claude/settings.json`), which turn off Claude Code's pull request footer and
  commit session link, keeping the `Co-Authored-By` trailer. A repository that needs its own settings keeps a `.claude/settings.json.lock` beside the file.
* Gradle wrapper.
* `.gitignore`.
* Issue templates (`.github/ISSUE_TEMPLATE/*`), the pull request template (`.github/PULL_REQUEST_TEMPLATE.md`), `LICENSE`,
  `MAINTAINING.md`, `config/HEADER` and `config/spotless.license.java`.
* Checkstyle's `config/checkstyle/checkstyle.xml` and `config/checkstyle/suppressions.xml`.

The sync opens an "Update common files" pull request in each repo. The Cliponaut app squash-merges each one whose
checks passed, whatever its risk tier and whichever branch it targets: the required
checks when the branch has any, all checks otherwise. Pull requests with failing checks, or that a branch rule refuses
(for example one requiring an approving review that micronaut-build cannot bypass), stay open for a maintainer.

Regarding the Gradle wrapper, the template repo checks every week if there is a new Gradle version. If there is, it will
upgrade the wrapper in the template repo itself, and via the files sync workflow this gets propagated to all repos. This
way we make sure we stay up-to-date regarding Gradle versions in all repos.

##### Customised workflow files

The files sync workflow copies the workflow files listed above verbatim, so it is not possible to have custom steps in
them and still be part of the sync process: any modification to those files will be overwritten the next time the files
sync workflow is executed.

The "Java CI" (`gradle.yml`) workflow does have the ability to have an optional setup step, though. If there is a `setup.sh`
file in the project root, it will be executed before invoking Gradle.

There are projects, such as micronaut-gcp and micronaut-kubernetes, that have made customizations to sync'ed workflows
because it's absolutely necessary. In those projects, the sync pull requests are manually merged so that the customizations
aren't lost. When merging them, keep `gradle.yml` and `graalvm-latest.yml` in step: Java CI calls GraalVM Latest CI as a
reusable workflow, so taking only one of the two either stops the native tests or breaks Java CI.

Note that it is perfectly possible to have new workflows that aren't part of the sync process.

#### Org sync

Files are only synced to the modules listed in `files-sync.json`, which share the template's Gradle build. Settings are
synced to every repository of the organisation that is not archived: every night, `org-sync.yml` in the template repo
applies the shared rulesets and labels to each one, changing them directly rather than through a pull request. Run it
by hand for one repository, or with "dry run" to see what it would change. A repository opts out with the topic
`org-sync-no-rulesets` or `org-sync-no-labels`, which only its admins can set. The temporary private forks of security
advisories (`*-ghsa-*`) are always skipped, and private repositories get no rulesets, because GitHub's Free plan has no
branch rules for them. When fewer than 500 calls of the token's hourly GitHub API quota are left, the run waits for it to
reset, so it never uses up the quota that releases and the other syncs share.

Labels: `.github/labels.json` in the template repo lists each
shared label with its colour and description. Every run creates the missing ones and updates the colour and description
of existing ones in each repo when they differ. A label can list `aliases`, such as GitHub's default `bug` for `type: bug`: an alias
found in a repo is renamed to the shared label, or, when both exist, its issues and pull requests get the shared label
and the alias is deleted. Other repo-specific labels are left alone. To rename a shared label, change its `name` and
add the old name to its `aliases`. `labels.json` itself is not copied to other repos; the sync runs
`.github/scripts/sync-labels.sh`, which takes `--dry-run` and retries each GitHub call three times before failing.

Branch protection is synced from `.github/rulesets.json` in the template repo (not copied) through
`.github/scripts/sync-rulesets.sh`, which takes `--prune` and `--dry-run`. It creates or updates three repository
rulesets:

* "Micronaut branches" blocks deleting and force-pushing the default branch and every `x.y.x` branch.
* "Micronaut required checks" requires `Java CI passed` and `license/cla` on the default branch. `Java CI passed` is
  the last job of the synced `gradle.yml`, and fails when any other Java CI job fails, so changing the JDK matrix never
  breaks the rule. The ruleset is only applied once the repo's `gradle.yml` has that job, so a repo whose sync pull
  request is not merged, or that keeps its own `gradle.yml`, is not blocked.
* "Micronaut review policy" requires the `required-reviews` commit status (see "Review policy") from the Cliponaut app
  on the default branch, once the repo's `gradle.yml` has the `Java CI passed` job. The status passes in repos that do
  not enforce the policy.

Organisation and repository admins can bypass all three. These are the only branch rules: the sync deletes every other
ruleset of a repo and every classic branch protection rule, so a rule added by hand in one repo is gone the next
night. So that a repo never loses its required checks, it keeps its old rules while one of them requires status checks
and "Micronaut required checks" does not apply yet. A repo with its own CI gets there by adding a job named
`Java CI passed` to its `gradle.yml`. Change the rules in `rulesets.json` instead. Managing rulesets needs admin on the repo, so the `GH_TOKEN` of the
sync needs it in every repository.

## Releases

The release process is highly automated and normally involves just publishing a GitHub release. But before you get there,
there are some parts you need to understand first.

First of all, all the repos have an automatic changelog generation mechanism: when a change is made to the repo
(a push event), it creates (or updates if there is already one) a draft release, calculating the next patch version. The
release notes will contain pull requests merged and issues closed since the last release.

When the module is ready for a new release, check the generated release notes, and make changes if needed (for example,
you can add an introduction paragraph highlighting some items included in the release). If the version you are going to
publish is not a new patch version, but a new minor or major, update the release notes text to reflect the new version.
If you are publishing a milestone or release candidate, check the pre-release checkbox.

Note that the release tags must be preceded with `v`, e.g.: `v1.2.3`.

The release workflow runs a vulnerability audit before publishing. Vulnerability findings are advisory for milestone and
release-candidate tags such as `v1.2.3-M1` and `v1.2.3-RC1`, but they remain blocking for GA releases.

Once you publish the GitHub release, the
[Release GitHub Action workflow](https://github.com/micronaut-projects/micronaut-project-template/blob/master/.github/workflows/release.yml)
will kick off, performing the following steps:

* Pre-release: sets the `projectVersion` property in `gradle.properties` to the release version, and commit and pushes
  the result.
* Builds the documentation guide, then publishes the artifacts to Maven Central. A docs build failure stops the release
  before anything is published.
* After publishing, separate jobs publish the guide to the `gh-pages` branch, generate the SLSA provenance, attach
  `artifacts.zip` to the release, and run post-release:
  * Determines the next patch version, and sets it as a `SNAPSHOT` version.
  * Closes the milestone that matches the release version, and creates a new one for the next patch.

A red release run means the release was not published to Maven Central. A job that fails after publishing leaves the
run green with a warning, and the run's summary lists the result of each step. Re-run that job on its own from the run
page; post-release is not idempotent, so check the version and milestones before re-running it.

If everything goes well, you now need to manually trigger the Maven Central publishing workflow via the GitHub UI.

If there is an issue with the release, it's important not to trigger the Maven Central publishing workflow because once
we publish a version to Maven Central we cannot change or remove it anymore.

There are some properties in `gradle.properties` that affect the release process:

* `githubBranch`: the current branch, usually `master`.
* `githubCoreBranch`: the Micronaut Core branch where the BOM update pull requests will be sent to.
* `bomProperty`: in Micronaut Core's `gradle.properties`, the property that represents this module's version.
* `bomProperties`: if needed, additional properties for the BOM pull request.

For example, assuming a module has the release `1.0.0` as the latest version published, which was included in the
Micronaut `2.2.0` BOM. If the next version you want to publish is:

* A new patch release (`1.0.1`): simply publish the existing draft release.
* A new minor release (`1.1.0`):
  * Before the release, push a `1.0.x` branch off `master`.
  * Bump the version in master to `1.1.0-SNAPSHOT`.
  * Set the `githubCoreBranch` property to `2.3.x` (or `3.0.x` if it will be the next one).
  * Edit the draft release setting the version to `1.1.0` in the release title, body, tag, etc.
  * Publish the release.
* A new major release (`2.0.0`):
  * Before the release, push a `1.0.x` branch off `master`.
  * Bump the version in master to `2.0.0-SNAPSHOT`.
  * Set the `githubCoreBranch` property to `3.0.x` (or `2.3.x` if this new major version doesn't introduce breaking changes).
  * Edit the draft release setting the version to `2.0.0` in the release title, body, tag, etc.
  * Publish the release.
