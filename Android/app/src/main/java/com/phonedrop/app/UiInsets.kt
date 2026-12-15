package com.phonedrop.app

import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

object UiInsets {

    fun configureSystemBars(activity: AppCompatActivity, lightBars: Boolean) {
        val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = lightBars
        controller.isAppearanceLightNavigationBars = lightBars
    }

    /** 仅给顶部（及左右刘海/挖孔）增加安全内边距，不消耗 insets 以便 BottomNavigationView 自行处理底部边距。 */
    fun applyTopInsets(view: View) {
        val baseL = view.paddingLeft
        val baseT = view.paddingTop
        val baseR = view.paddingRight
        val baseB = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(baseL + sys.left, baseT + sys.top, baseR + sys.right, baseB)
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }

    fun applyAllSystemInsets(view: View) {
        val baseL = view.paddingLeft
        val baseT = view.paddingTop
        val baseR = view.paddingRight
        val baseB = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(baseL + sys.left, baseT + sys.top, baseR + sys.right, baseB + sys.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }

    fun applyBottomInsets(view: View) {
        val baseL = view.paddingLeft
        val baseT = view.paddingTop
        val baseR = view.paddingRight
        val baseB = view.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(baseL, baseT, baseR, baseB + sys.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }
}
