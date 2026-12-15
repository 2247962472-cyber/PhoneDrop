package com.phonedrop.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

class PairActivity : AppCompatActivity() {
    private lateinit var tvStep: TextView
    private lateinit var tvMsg: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnScan: Button
    private lateinit var btnManual: Button
    @Volatile private var connecting = false

    private val scan = registerForActivityResult(ScanContract()) { r ->
        val text = r.contents ?: return@registerForActivityResult
        connect(text)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!intent.getBooleanExtra("repair", false) && Store.load(this) != null) {
            goMain()
            return
        }
        setContentView(R.layout.activity_pair)
        UiInsets.configureSystemBars(this, lightBars = true)
        UiInsets.applyAllSystemInsets(findViewById(R.id.pairRoot))
        tvStep = findViewById(R.id.tvStep)
        tvMsg = findViewById(R.id.tvMsg)
        progress = findViewById(R.id.progress)
        btnScan = findViewById(R.id.btnScan)
        btnManual = findViewById(R.id.btnManual)

        btnScan.setOnClickListener {
            if (connecting) return@setOnClickListener
            val o = ScanOptions()
                .setCaptureActivity(PortraitCaptureActivity::class.java)
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("将电脑端 PhoneDrop 的二维码放入取景框")
                .setBeepEnabled(false)
                .setOrientationLocked(true)
            scan.launch(o)
        }
        btnManual.setOnClickListener {
            if (connecting) return@setOnClickListener
            connect(findViewById<EditText>(R.id.etManual).text.toString())
        }
    }

    private fun setStep(text: String?) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (text.isNullOrEmpty()) {
                tvStep.visibility = View.GONE
            } else {
                tvStep.text = text
                tvStep.visibility = View.VISIBLE
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        connecting = busy
        btnScan.isEnabled = !busy
        btnManual.isEnabled = !busy
        progress.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun goMain() {
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(i)
        finish()
    }

    private fun connect(text: String) {
        if (connecting) return
        val p = PairParser.parse(text)
        if (p == null) {
            tvMsg.text = "无法识别的内容，请扫描电脑端二维码或输入 ip:端口:token"
            return
        }
        tvMsg.text = ""
        setBusy(true)
        setStep("正在查找电脑（共 ${p.ips.size} 个地址）…")
        val appCtx = applicationContext

        Thread {
            var err: String? = null
            var resolved: Pair<String, String>? = null
            try {
                resolved = Api.resolve(p)
                if (resolved == null) {
                    err = NO_IP_HINT
                } else {
                    val (ip, pcName) = resolved
                    setStep("已找到 $pcName（$ip），正在验证配对码…")
                    Api.auth(p, ip)
                    val saved = p.copy(name = if (p.name == "电脑") pcName else p.name)
                    Store.save(appCtx, saved)
                    Conn.set(true, ip, saved.name, "")
                    try {
                        SyncService.reconnect(appCtx)
                    } catch (_: Exception) {
                    }
                    setStep("配对成功，正在进入主界面…")
                }
            } catch (e: UnauthorizedException) {
                err = "token 错误，请确认二维码/输入是否最新"
            } catch (e: Exception) {
                err = "连接失败：${e.message}"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setBusy(false)
                if (err != null || resolved == null) {
                    tvStep.visibility = View.GONE
                    tvMsg.text = err ?: "连接失败"
                    return@runOnUiThread
                }
                goMain()
            }
        }.start()
    }
}
