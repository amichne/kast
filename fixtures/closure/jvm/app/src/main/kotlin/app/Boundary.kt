package app

import legacy.JavaStore
import legacy.LegacyRecord
import retired.RetiredClient //#import-type
import retired.RetiredPort //#import-only

fun readCount(store: JavaStore): Int = store.count //#reads-count

fun readRecord(record: LegacyRecord): Int = record.id //#reads-record

fun accept(client: RetiredClient?): Boolean = client == null //#type-only
