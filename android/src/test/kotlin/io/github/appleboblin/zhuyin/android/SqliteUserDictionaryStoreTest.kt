package io.github.appleboblin.zhuyin.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.appleboblin.zhuyin.UserDictionaryStore
import io.github.appleboblin.zhuyin.UserDictionaryStoreContract
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteUserDictionaryStoreTest : UserDictionaryStoreContract() {
    override fun openStore(clock: () -> Long): UserDictionaryStore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // The contract opens more than one store in a test, so every store
        // gets its own database file.
        val name = "user-dictionary-contract-${UUID.randomUUID()}.db"
        return SqliteUserDictionaryStore(context, name, clock)
    }
}
