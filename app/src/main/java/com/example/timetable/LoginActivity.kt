package com.example.timetable

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {

    private lateinit var edUser: EditText
    private lateinit var edPass: EditText
    private lateinit var edCaptcha: EditText
    private lateinit var imgCaptcha: ImageView
    private lateinit var cbRemember: CheckBox
    private lateinit var btnLogin: TextView
    private lateinit var tvStatus: TextView
    private lateinit var progress: ProgressBar

    private val api by lazy { TimetableApi(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        ThemeUtil.applySystemBars(this)

        edUser = findViewById(R.id.edCasUser)
        edPass = findViewById(R.id.edCasPass)
        edCaptcha = findViewById(R.id.edCaptcha)
        imgCaptcha = findViewById(R.id.imgCaptcha)
        cbRemember = findViewById(R.id.cbRemember)
        btnLogin = findViewById(R.id.btnLogin)
        tvStatus = findViewById(R.id.tvStatus)
        progress = findViewById(R.id.progress)

        // Creds 沿用模板的四槽位：前两个是 VPN（广生态没有），后两个是学号 / 密码
        val saved = Creds.read(this)
        edUser.setText(saved[2])
        edPass.setText(saved[3])
        cbRemember.isChecked = Creds.remember(this)

        val btnOffline = findViewById<TextView>(R.id.btnOffline)
        val cm = api.cachedMeta()
        if (cm != null && api.cachedWeek(cm, cm.nowWeek) != null) {
            btnOffline.visibility = View.VISIBLE
            btnOffline.setOnClickListener { goTimetable() }
        }

        if (api.hasSession()) {
            tvStatus.text = "正在恢复上次的登录…"
            goTimetable()
            return
        }

        // 强智登录页默认要求图形验证码，而且验证码绑定在会话 Cookie 上，
        // 所以这里先清一次旧会话，再取图；正式登录时不能再清，否则验证码作废。
        api.reset()
        refreshCaptcha(false)

        imgCaptcha.setOnClickListener { refreshCaptcha(true) }
        btnLogin.setOnClickListener { doLogin() }

        enterWithMotion()
    }

    /** 2.0：标题、表单卡、记住我、登录按钮按 40ms 间隔依次浮入，打开就有「在动」的感觉 */
    private fun enterWithMotion() {
        val content = findViewById<ViewGroup>(android.R.id.content) ?: return
        val scroll = content.getChildAt(0) as? ViewGroup ?: return
        val col = scroll.getChildAt(0) as? LinearLayout ?: return
        val views = ArrayList<View>(col.childCount)
        for (i in 0 until col.childCount) {
            val v = col.getChildAt(i)
            if (v.visibility == View.VISIBLE) views.add(v)
        }
        Motion.stagger(views, step = 40, dy = 16f, dur = 260, maxDelay = 300)
    }

    private fun refreshCaptcha(clearInput: Boolean) {
        if (clearInput) edCaptcha.setText("")
        lifecycleScope.launch {
            val bmp = api.captchaBitmap()
            runOnUiThread {
                if (bmp != null) {
                    imgCaptcha.setImageBitmap(bmp)
                    Motion.reveal(imgCaptcha, dy = 0f, dur = 180)
                } else {
                    imgCaptcha.setImageDrawable(null)
                    toast("验证码加载失败，点图片重试")
                }
            }
        }
    }

    private fun doLogin() {
        val user = edUser.text.toString().trim()
        val pass = edPass.text.toString()
        val code = edCaptcha.text.toString().trim()

        if (user.isEmpty() || pass.isEmpty()) {
            toast("请填写学号和密码")
            return
        }
        if (code.isEmpty()) {
            toast("请输入图片里的验证码")
            return
        }

        val remember = cbRemember.isChecked
        if (!remember) Creds.clearCredentials(this)

        setBusy(true)
        lifecycleScope.launch {
            try {
                // clearSession = false：保留刚才取验证码用的那个会话
                api.login("", "", user, pass, code, false) { step ->
                    runOnUiThread { tvStatus.text = step }
                }
                // 登录成功后再保存密码，避免验证码输错时用错误密码覆盖旧凭据
                Creds.setActiveUser(this@LoginActivity, user)
                if (remember) Creds.save(this@LoginActivity, "", "", user, pass)

                // 只在这个账号与本地课表归属不一致时清缓存；同一账号退出再登录，课表保留
                val owner = Cache.owner(this@LoginActivity)
                if (owner.isNotBlank() && owner != user) Cache.clearAll(this@LoginActivity)
                Cache.setOwner(this@LoginActivity, user)

                tvStatus.text = "正在获取课表…"
                try {
                    val m = api.fetchMeta()
                    val d = api.fetchWeek(m, m.nowWeek)
                    tvStatus.text = "完成：${m.semesterName} 第 ${m.nowWeek} 周，共 ${d.items.size} 节"
                } catch (e: Exception) {
                    // 登录本身已经成功；课表拉取失败也不要把人挡在登录页
                    tvStatus.text = "登录成功，课表拉取失败：${e.message ?: "网络异常"}，进入 App 后可重试"
                    toast("登录成功，但课表暂未拉到，可先看本地缓存")
                }
                goTimetable()
            } catch (e: CaptchaInvalidException) {
                tvStatus.text = "验证码不对：${e.message}"
                toast("验证码不对，已换一张")
                refreshCaptcha(true)
                setBusy(false)
            } catch (e: Exception) {
                tvStatus.text = "失败：${e.message}"
                toast(e.message ?: "登录失败")
                refreshCaptcha(true)
                setBusy(false)
            }
        }
    }

    private fun goTimetable() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun setBusy(busy: Boolean) {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        btnLogin.isEnabled = !busy
        btnLogin.alpha = if (busy) 0.6f else 1f
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
