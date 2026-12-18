# zhuyin-engine

The Zhuyin (注音) engine from [Dynamic Zhuyin Keyboard](https://github.com/RaibowSky/dynamic-zhuyin-keyboard) v1.4.0, taken out of the app and made into a Kotlin library. It turns typed Zhuyin into Traditional Chinese candidates, learns from your picks, and suggests the next word. It has no keyboard UI of its own: [appleboblin/HeliBoard](https://github.com/appleboblin/HeliBoard) is the keyboard that uses it.

This is a personal project, built for one person's daily keyboard. There are no releases and no support, and it isn't affiliated with Dynamic Zhuyin Keyboard. Issues and pull requests are welcome, but there's no guarantee they'll be looked at. Feel free to fork it.

## Modules

| Module | What's in it |
| --- | --- |
| `core` | Pure Kotlin/JVM: the typing session, the dictionary lookup, candidate ranking, next words and an in-memory word store |
| `android` | `SqliteUserDictionaryStore`, which keeps the user's word list and learned picks in SQLite on the phone |
| `bench` | A command-line benchmark that types readings through a session and checks the first candidates |

The dictionary data lives in `data/` and isn't packed into the `core` jar. The host app ships the two tables (`zhuyin_cedict.tsv` and `next_word.tsv`) and opens them itself.

## Using it

A host creates one `ZhuyinSession` per keyboard and feeds it keys. Each call returns a `SessionEdit`, or `null` when the host should handle the key itself:

```kotlin
val lexicon = BundledLexicon(dictionaryBytes) { Files.newInputStream(nextWordsPath) }
val session = ZhuyinSession(lexicon, store = InMemoryUserDictionaryStore())
session.personalized = true
session.learning = true

session.type("ㄋ")
session.type("ㄧ")
val edit = session.type("ˇ")       // edit.commit == "", edit.composing == "ㄋㄧˇ"
val first = session.candidates[0]  // e.g. 你
val done = session.pick(0)         // done.commit == "你"
```

The host commits `edit.commit` to the text field, shows `edit.composing` (the reading not yet converted) wherever it likes, and reads `candidates`, `selectedIndex` and `nextWords` to fill its strip. `confirm()`, `finish()` and `commitRaw()` end the composition in different ways, and `reset()` starts a new field. The KDoc on `ZhuyinSession` and `SessionEdit` spells out each call and the selection rules.

`personalized` turns the user's own words and learning on (off in password and incognito fields); `learning` lets new picks be recorded. A `UserDictionaryStore` is optional: without one, the session ranks by the dictionary alone.

## Building and testing

The Nix flake provides JDK 17 and the Android SDK:

```
nix develop
./gradlew build test
```

That builds every module and runs all the tests, as CI does. To run the benchmark on the seed phrases:

```
./gradlew :bench:run --args="bench/phrases.tsv"
```

To print dictionary load, long-typing and cold prefix-lookup timings (no threshold, useful before and after a lookup change):

```
./gradlew :bench:run --args="--timing"
```

The timing check maps the dictionary into a direct buffer, as the app does. To see a debuggable build's cost more closely, run it with the JIT interpreter:

```
JAVA_OPTS=-Xint ./gradlew :bench:run --args="--timing"
```

## Licence

The code is Apache-2.0 (`LICENSE`). Most of it is ported from Dynamic Zhuyin Keyboard, also Apache-2.0; each ported file says where it came from.

The dictionary data keeps its own licences:
- CC-CEDICT, CC BY-SA 4.0;
- McBopomofo's phrase readings and frequencies, MIT;
- libtabe, BSD-style, for the readings McBopomofo's came from.

`NOTICE` lists the sources and versions, and the licence files are in `data/`. Keep them with any copy of the tables.
