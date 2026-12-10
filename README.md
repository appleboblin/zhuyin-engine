# zhuyin-engine

The Zhuyin (Bopomofo) engine from Dynamic Zhuyin Keyboard v1.4.0, as a Kotlin
library. It has no Android UI.

- `core`: the typing session and dictionary lookups, in pure Kotlin/JVM.
- `android`: a SQLite implementation of the user dictionary store.
- `bench`: a small program that types a list of readings and reports how often
  the expected text is ranked first, or in the first three or nine.

## Host contract

`ZhuyinSession` holds one typing session. The host feeds it Zhuyin symbols and
tone marks with `type`, a space with `space` and a backspace with `backspace`.
Each call returns a `SessionEdit`, or `null` when the session did not handle the
key and the host should do its usual thing. Read `candidates` for the candidate
strip and call `pick` to choose one. The session is not thread-safe; call it
from one thread.

`SessionEdit` says how to update the text field. Replace the old composition
with `commit` followed by `composing`, starting where that composition began,
then set the field caret to `compositionStart + commit.length + selectionStart`
(or `selectionEnd`). `composing` is the converted text followed by the reading
still being typed. `convertedLength` says how many characters at its start are
converted, so the host can style the two parts.

`UserDictionaryStore` is where the session keeps the user's own words and what
it learns from their picks. `core` provides `InMemoryUserDictionaryStore`;
`android` provides `SqliteUserDictionaryStore`.

A small example, using the bundled data. It is not compiled as part of the
build.

```kotlin
val lexicon = BundledLexicon(
    dictionary = ByteBuffer.wrap(Files.readAllBytes(Path.of("data/zhuyin_cedict.tsv"))),
    openNextWords = { Files.newInputStream(Path.of("data/next_word.tsv")) }
)
val session = ZhuyinSession(lexicon, InMemoryUserDictionaryStore())

val edit = session.type("ㄋ")
if (edit != null) {
    // Replace the old composition at compositionStart with
    // edit.commit + edit.composing, then set the field caret to
    // compositionStart + edit.commit.length + edit.selectionStart.
}
```

## Building and testing

`nix develop` gives the toolchain: JDK 17, Android SDK platform 37.0 and
build-tools 36.0.0. Then:

```
./gradlew build test
```

This builds the modules and runs the tests, as CI does.

To run the benchmark, from the repository root:

```
./gradlew :bench:run --args="bench/phrases.tsv"
```

It reads `bench/phrases.tsv` (`zhuyin`, a tab, then the expected text) and
prints how often the expected text ranks first, in the first three, and in the
first nine.

## Personal project

This is built for one person's daily use, in `appleboblin/HeliBoard`. There are
no releases and no support. Issues and pull requests are welcome, but they may
not be looked at. Feel free to fork it.

## Licences

The code is Apache-2.0; see `LICENSE`.

The dictionary data in `data/` keeps its own licences, separate from the code:

- CC-CEDICT, CC BY-SA 4.0.
- McBopomofo's phrase readings and frequencies, MIT.
- libtabe's BSD-style notices for the phrase readings.

`NOTICE` records where the engine and the data come from, and `data/` holds the
licence files.
