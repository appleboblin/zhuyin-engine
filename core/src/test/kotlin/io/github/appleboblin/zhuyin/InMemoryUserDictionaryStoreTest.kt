package io.github.appleboblin.zhuyin

class InMemoryUserDictionaryStoreTest : UserDictionaryStoreContract() {
    override fun openStore(clock: () -> Long): UserDictionaryStore =
        InMemoryUserDictionaryStore(clock)
}
