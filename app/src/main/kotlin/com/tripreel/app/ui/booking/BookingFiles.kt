package com.tripreel.app.ui.booking

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.util.UUID

/**
 * 订单截图存一份到 App 私有目录：相册里删了也还在，断网能看。
 * 放 noBackup 目录：里面有姓名证件号，不进系统云备份。函数都读写磁盘，在 IO 线程调。
 */
object BookingFiles {
    private fun dir(context: Context) = File(context.noBackupFilesDir, "bookings").apply { mkdirs() }

    fun file(context: Context, name: String) = File(dir(context), name)

    /** 复制进来，返回文件名；不是能打开的图片返回 null。 */
    fun import(context: Context, uri: Uri): String? {
        val f = file(context, UUID.randomUUID().toString() + ".img")
        val ok = runCatching {
            context.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, size)
            size.outWidth > 0
        }.getOrDefault(false)
        if (!ok) f.delete()
        return f.name.takeIf { ok }
    }

    fun delete(context: Context, names: Collection<String>) = names.forEach { file(context, it).delete() }

    /** 清掉没有订单在用的图（录到一半 App 被杀留下的）。一天内的先留着，可能正在录。 */
    fun sweep(context: Context, inUse: Set<String>) {
        val before = System.currentTimeMillis() - 24 * 3_600_000L
        dir(context).listFiles()?.filter { it.name !in inUse && it.lastModified() < before }?.forEach { it.delete() }
    }
}
