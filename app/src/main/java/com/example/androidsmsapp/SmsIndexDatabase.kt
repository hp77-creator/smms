package com.example.androidsmsapp

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Local SQLite index for full-text SMS search (FTS4) and on-device analytics.
 * Uses WAL mode so background sync never blocks UI reads, and standard FTS4
 * (supported across all API 26+ Android SQLite builds).
 */
class SmsIndexDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(CREATE_MESSAGES_TABLE)
        db.execSQL(CREATE_MESSAGES_FTS_TABLE)
        db.execSQL(CREATE_TRIGGER_INSERT)
        db.execSQL(CREATE_TRIGGER_BEFORE_DELETE)
        db.execSQL(CREATE_TRIGGER_BEFORE_UPDATE)
        db.execSQL(CREATE_TRIGGER_AFTER_UPDATE)
        db.execSQL(CREATE_INDEX_THREAD_TS)
        db.execSQL(CREATE_INDEX_TXNS)
        db.execSQL(CREATE_INDEX_TRAI_TS)
        db.execSQL(CREATE_MUTED_SENDERS_TABLE)
        db.execSQL(CREATE_SYNC_STATE_TABLE)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            db.execSQL("PRAGMA recursive_triggers = ON;")
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TRIGGER IF EXISTS messages_ai")
        db.execSQL("DROP TRIGGER IF EXISTS messages_ad")
        db.execSQL("DROP TRIGGER IF EXISTS messages_bd")
        db.execSQL("DROP TRIGGER IF EXISTS messages_bu")
        db.execSQL("DROP TRIGGER IF EXISTS messages_au")
        db.execSQL("DROP TABLE IF EXISTS messages_fts")
        db.execSQL("DROP TABLE IF EXISTS messages")
        // Preserve muted_senders across index rebuilds/migrations
        db.execSQL("DROP TABLE IF EXISTS sync_state")
        onCreate(db)
    }

    companion object {
        const val DATABASE_NAME = "siftms_index.db"
        const val DATABASE_VERSION = 1

        const val CREATE_MESSAGES_TABLE = """
            CREATE TABLE IF NOT EXISTS messages (
                id INTEGER PRIMARY KEY,
                thread_id INTEGER NOT NULL,
                sender TEXT NOT NULL,
                body TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                is_incoming INTEGER NOT NULL DEFAULT 1,
                trai_category TEXT,
                is_otp INTEGER NOT NULL DEFAULT 0,
                txn_type TEXT,
                amount_paise INTEGER,
                payment_rail TEXT,
                merchant TEXT,
                is_bill_reminder INTEGER NOT NULL DEFAULT 0,
                is_recurring INTEGER NOT NULL DEFAULT 0,
                metadata TEXT
            );
        """

        // External-content FTS4 table (available natively on API 26+, unlike FTS5)
        const val CREATE_MESSAGES_FTS_TABLE = """
            CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts USING fts4(
                content="messages",
                sender,
                body,
                tokenize=unicode61
            );
        """

        const val CREATE_TRIGGER_INSERT = """
            CREATE TRIGGER IF NOT EXISTS messages_ai AFTER INSERT ON messages BEGIN
                INSERT INTO messages_fts(docid, sender, body)
                VALUES (new.id, new.sender, new.body);
            END;
        """

        // External-content FTS4 reads old values from content="messages", so DELETE from FTS4
        // must happen BEFORE the row is deleted/updated in messages.
        const val CREATE_TRIGGER_BEFORE_DELETE = """
            CREATE TRIGGER IF NOT EXISTS messages_bd BEFORE DELETE ON messages BEGIN
                DELETE FROM messages_fts WHERE docid = old.id;
            END;
        """

        const val CREATE_TRIGGER_BEFORE_UPDATE = """
            CREATE TRIGGER IF NOT EXISTS messages_bu BEFORE UPDATE ON messages BEGIN
                DELETE FROM messages_fts WHERE docid = old.id;
            END;
        """

        const val CREATE_TRIGGER_AFTER_UPDATE = """
            CREATE TRIGGER IF NOT EXISTS messages_au AFTER UPDATE ON messages BEGIN
                INSERT INTO messages_fts(docid, sender, body)
                VALUES (new.id, new.sender, new.body);
            END;
        """

        const val CREATE_INDEX_THREAD_TS = """
            CREATE INDEX IF NOT EXISTS idx_messages_thread_ts
            ON messages(thread_id, timestamp DESC);
        """

        const val CREATE_INDEX_TXNS = """
            CREATE INDEX IF NOT EXISTS idx_txns
            ON messages(timestamp, txn_type, amount_paise, payment_rail, merchant)
            WHERE txn_type IS NOT NULL;
        """

        const val CREATE_INDEX_TRAI_TS = """
            CREATE INDEX IF NOT EXISTS idx_trai_category_ts
            ON messages(trai_category, timestamp);
        """

        const val CREATE_MUTED_SENDERS_TABLE = """
            CREATE TABLE IF NOT EXISTS muted_senders (
                sender_key TEXT PRIMARY KEY,
                display_sender TEXT NOT NULL,
                muted_at INTEGER NOT NULL
            );
        """

        const val CREATE_SYNC_STATE_TABLE = """
            CREATE TABLE IF NOT EXISTS sync_state (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
        """

        @Volatile
        private var instance: SmsIndexDatabase? = null

        fun getInstance(context: Context): SmsIndexDatabase {
            return instance ?: synchronized(this) {
                instance ?: SmsIndexDatabase(context).also { instance = it }
            }
        }

        internal fun resetForTesting(context: Context) {
            synchronized(this) {
                instance?.close()
                instance = null
                context.applicationContext.deleteDatabase(DATABASE_NAME)
            }
        }
    }
}
