# AGENTS.md: appleboblin/zhuyin-engine

This repo is the Zhuyin engine for the owner's keyboard: Dynamic Zhuyin Keyboard's engine as a Kotlin library, with no keyboard UI.
- `core` is pure Kotlin/JVM.
- `android` holds the SQLite store.
- `bench` is the command-line benchmark.

The keyboard that uses it is `appleboblin/HeliBoard` (`~/github/HeliBoard`), through a git submodule.

The plans, and the issues that span both code repos, live in the owner's planning repo, `appleboblin/zhuyin-keyboard` (`~/github/zhuyin-keyboard`). Before design work, read `docs/heliboard/PLAN.md` there, along with its `GLOSSARY.md` for the words to use and its `docs/adr/`.

## Licence

The code is Apache-2.0 (`LICENSE`). The dictionary data keeps its own licences, listed in `NOTICE`:
- CC-CEDICT (CC BY-SA 4.0);
- McBopomofo (MIT);
- libtabe's BSD-style notices.

Their licence files in `data/` are copied word for word: never edit them. Update `NOTICE` whenever third-party code or data is added.

## Building and testing

- `nix develop` gives the toolchain: JDK 17, Android SDK platform 37 and build-tools 36.0.0.
- `./gradlew build test` builds every module and runs the tests, as CI does.
- `./gradlew :bench:run --args="bench/phrases.tsv"` runs the benchmark on the seed phrases.

## Source project

Never open PRs, issues or comments on `RaibowSky/dynamic-zhuyin-keyboard`. Anything offered upstream later is written and understood by the owner.

## Working agreement

- Don't assume how something should look or work: ask.
- Before a design or architecture change, propose 2–3 options with trade-offs and a recommendation. Nothing is final until the owner approves.
- Never run `adb` commands that change the owner's phone (install, push, settings) unless the owner asks for that run. Reading logs is fine when asked.

## Git workflow

- Never commit or push to `main`. Every change goes through a pull request into `main`, on a branch named for it in kebab case, e.g. `unlearn-last-commit`: `gh pr create --repo appleboblin/zhuyin-engine --base main`. Pushing the branch is fine when asked.
- Never run force pushes or history rewrites (`reset --hard`, `rebase`, `commit --amend`, `filter-*`), or commands that throw away uncommitted work (`clean -f`, `checkout -f`/`--`, `restore`). Print the exact command for the owner to run and say why it's needed.

## Commit and PR style

Write for someone who knows the keyboard but hasn't read the plans or the code.

- PRs are squash-merged. The PR title and description become the commit message, and GitHub adds "(#N)" to the title, so the owner can merge on GitHub without editing anything.
- PR title: a short, plain summary of what changed, e.g. "Unlearn the last commit's learning".
- PR description: a few short bullets, one per change, saying what changed and why in plain words. Say what was tested and what wasn't. No headings, no diff blocks: GitHub already shows the changes.
- When more than one model built or fixed a PR, one bullet in its description says so in plain words, followed by what each one changed, e.g. "Built by DeepSeek V4.1 Flash from issue #2; reviewed and fixed by Claude Opus 5.5". Add your own bullets; another model's bullets stay as it wrote them, apart from facts that have gone stale.
- Commits on the branch follow the same style: a short summary line and an optional bullet body, then the credit lines below.

## Credit lines

Every model that worked on a PR signs it with its own credit line, using its own model name and the address of the tool running it:

| Tool        | Address                 |
| ----------- | ----------------------- |
| Claude Code | `noreply@anthropic.com` |
| OpenCode    | `noreply@opencode.ai`   |

Running in a tool that isn't listed? Ask the owner for its address and add a row here in the same PR.

| You…                                                                   | Your line, at the end of…                        |
| ---------------------------------------------------------------------- | ------------------------------------------------ |
| wrote or changed files in a commit, including fixes a review asked for | that commit: `Co-Authored-By: <model> <address>` |
| posted a comment on a PR or issue: a review, a follow-up, a reply      | that comment: `Reviewed-by: <model> <address>`   |

e.g. `Co-Authored-By: DeepSeek V4.1 Flash 1017 <noreply@opencode.ai>`, `Reviewed-by: Claude Opus 5.5 <noreply@anthropic.com>`. When several models wrote a commit, it ends with one `Co-Authored-By:` line per model. A credit line belongs to the model it names: you write and change your own, and other models' lines and comments stay exactly as they wrote them.

`Reviewed-by:` is how the owner tells which model said what in a PR's conversation, so it lives on comments only. The PR description carries no credit lines at all: it becomes the squash commit's message and ends with its last bullet, and GitHub adds the commits' `Co-Authored-By:` lines when it squashes. Naming the models in a bullet, as above, is plain text, not a credit line. A squash message written by hand (`gh pr merge --squash --subject … --body …`) ends with every `Co-Authored-By:` line from the branch's commits, because GitHub doesn't add them to a message passed this way.

Credit lines are the only sign-off: no "Generated with Claude Code" line and no `Claude-Session:` line.
