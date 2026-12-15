package com.phonedrop.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** 分享菜单入口：无界面，转交 SyncService 上传后立即关闭。 */
class ShareReceiverActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = ArrayList<Uri>()
        val i = intent
        try {
            if (i.action == Intent.ACTION_SEND) {
                (if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris.add(it) }
            } else if (i.action == Intent.ACTION_SEND_MULTIPLE) {
                val l = if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                l?.let { uris.addAll(it) }
            }
            if (uris.isEmpty()) i.clipData?.let { c -> for (k in 0 until c.itemCount) c.getItemAt(k).uri?.let { uris.add(it) } }
        } catch (e: Exception) { }

        val sharedText = if (uris.isEmpty() && i.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT) else null

        when {
            Store.load(this) == null -> {
                Toast.makeText(this, "请先在 PhoneDrop 中配对电脑", Toast.LENGTH_LONG).show()
                startActivity(Intent(this, PairActivity::class.java))
            }
            !sharedText.isNullOrBlank() -> {
                try {
                    SyncService.sendText(this, sharedText)
                    Toast.makeText(this, "已发送文本到电脑", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "发送失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            uris.isEmpty() -> Toast.makeText(this, "没有可传输的内容", Toast.LENGTH_LONG).show()
            else -> {
                try {
                    SyncService.upload(this, uris)
                    Toast.makeText(this, "已开始上传 ${uris.size} 个文件到电脑", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "无法启动上传：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
        finish()
    }
}
