package com.khoborpata.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.animation.ValueAnimator
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.BreakIterator

/**
 * Material 3 component স্তর — কোনো AndroidX/Material dependency ছাড়া,
 * শুধু Views + RippleDrawable + GradientDrawable + canvas-আঁকা vector আইকন দিয়ে।
 * সব রঙ [ColorTokens] থেকে; এখানে থিম-নির্ভর হার্ডকোড রঙ নেই।
 */
class Ui(val ctx: Context, val t: ColorTokens, val fontScale: Float) {

    fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()
    fun dpF(v: Float): Float = v * ctx.resources.displayMetrics.density

    /** System animation বন্ধ থাকলে (animator duration scale ০) animation চলবে না। */
    val animationsEnabled: Boolean = animationsEnabled(ctx)

    /** Bornomala typeface (Regular/Bold) — সব বাংলা/ইংরেজি/সংখ্যা লেখায় কেন্দ্রীয়ভাবে। */
    fun typeface(weight: Int): Typeface = bornomala(ctx, bold = weight == Typeface.BOLD)

    companion object {
        @Volatile private var regularFont: Typeface? = null
        @Volatile private var boldFont: Typeface? = null
        @Volatile private var fontLoadFailed = false

        /**
         * assets/fonts/Bornomala-*.ttf থেকে একবারই load (cache)।
         * Bornomala-তে বাংলা + Latin + বাংলা/ইংরেজি সংখ্যা সবই আছে (cmap যাচাই করা);
         * তবু load ব্যর্থ হলে system default fallback — অ্যাপ ভাঙবে না।
         */
        fun bornomala(ctx: Context, bold: Boolean): Typeface {
            if (fontLoadFailed) return Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
            val cached = if (bold) boldFont else regularFont
            if (cached != null) return cached
            synchronized(this) {
                val again = if (bold) boldFont else regularFont
                if (again != null) return again
                return try {
                    val path = if (bold) "fonts/Bornomala-Bold.ttf" else "fonts/Bornomala-Regular.ttf"
                    val tf = Typeface.createFromAsset(ctx.applicationContext.assets, path)
                    if (bold) boldFont = tf else regularFont = tf
                    tf
                } catch (e: Exception) {
                    fontLoadFailed = true
                    Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
                }
            }
        }

        fun animationsEnabled(ctx: Context): Boolean = try {
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
        } catch (e: Exception) { true }
    }

    // ---------- আকার / ripple ----------
    fun shape(fill: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
        }

    fun circle(fill: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    /** Ripple-সহ পটভূমি; ripple রঙ foreground রঙের হালকা ছায়া। */
    fun rippleBg(fill: Int, radiusDp: Int, rippleColor: Int, strokeColor: Int? = null): RippleDrawable {
        val content = shape(fill, radiusDp, strokeColor)
        val mask = shape(Color.WHITE, radiusDp)
        val alpha = Color.argb(56, Color.red(rippleColor), Color.green(rippleColor), Color.blue(rippleColor))
        return RippleDrawable(ColorStateList.valueOf(alpha), content, mask)
    }

    fun rippleCircle(fill: Int, rippleColor: Int): RippleDrawable {
        val alpha = Color.argb(56, Color.red(rippleColor), Color.green(rippleColor), Color.blue(rippleColor))
        return RippleDrawable(ColorStateList.valueOf(alpha), circle(fill), circle(Color.WHITE))
    }

    // ---------- premium surface (CSS-ধাঁচের effect, native drawable-এ) ----------
    /** সূক্ষ্ম gradient: ওপরে হালকা, নিচে মূল রঙ — token রঙ থেকেই। */
    fun gradientShape(top: Int, bottom: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)).apply {
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    /**
     * কার্ডের বহুস্তর পটভূমি: gradient + সূক্ষ্ম border + ওপরের ধারে inner highlight রেখা।
     * নরম shadow আসে view elevation + token shadow রঙ থেকে (applySoftShadow)।
     */
    fun cardBackground(fill: Int, radiusDp: Int, strokeColor: Int?, rippleColor: Int?): android.graphics.drawable.Drawable {
        val base = gradientShape(blendColor(fill, t.surface, 0.45f), fill, radiusDp, strokeColor)
        val highlight = GradientDrawable().apply {
            // ওপরের ধারে হালকা আলোর রেখা (dark-এও সূক্ষ্ম)
            setColor(withAlpha(Color.WHITE, if (t.background == Themes.dark.background) 36 else 150))
            cornerRadius = dp(radiusDp).toFloat()
        }
        val layered = LayerDrawable(arrayOf(base, highlight)).apply {
            // highlight শুধু ওপরের ১dp রেখা হিসেবে দেখা যাবে
            setLayerInset(1, dp(radiusDp), 0, dp(radiusDp), 0)
            if (Build.VERSION.SDK_INT >= 23) {
                setLayerHeight(1, dp(1))
                setLayerGravity(1, Gravity.TOP)
            }
        }
        if (rippleColor == null) return layered
        val alpha = Color.argb(48, Color.red(rippleColor), Color.green(rippleColor), Color.blue(rippleColor))
        return RippleDrawable(ColorStateList.valueOf(alpha), layered, shape(Color.WHITE, radiusDp))
    }

    /** Glass bar পটভূমি: translucent gradient + নিচে/ওপরে সূক্ষ্ম border। */
    fun glassBackground(topBar: Boolean): LayerDrawable {
        // Bottom bar পুরো অস্বচ্ছ — পেছনের লেখা দেখা গেলে (content bleed)
        // nav-এর লেখা পড়া যায় না (Easin-এর screenshot)। Top bar হালকা glass।
        val top = withAlpha(blendColor(t.surface, t.surfaceContainerLow, 0.4f), 255)
        val bottom = withAlpha(t.surface, 255)
        val base = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (topBar) intArrayOf(top, bottom) else intArrayOf(bottom, top)
        )
        val edge = GradientDrawable().apply { setColor(withAlpha(t.outlineVariant, 200)) }
        return LayerDrawable(arrayOf(base, edge)).apply {
            if (Build.VERSION.SDK_INT >= 23) {
                setLayerHeight(1, dp(1))
                setLayerGravity(1, if (topBar) Gravity.BOTTOM else Gravity.TOP)
            }
        }
    }

    /** নরম বহুস্তর shadow: elevation + token-ভিত্তিক ambient/spot রঙ (API 28+)। */
    fun applySoftShadow(view: View, elevationDp: Float = 2f) {
        view.elevation = dpF(elevationDp)
        if (Build.VERSION.SDK_INT >= 28) {
            val shadow = withAlpha(blendColor(t.onSurface, t.primary, 0.35f), 90)
            view.outlineAmbientShadowColor = shadow
            view.outlineSpotShadowColor = shadow
        }
    }

    /** কার্ড/বোতাম চাপে হালকা scale (ripple-এর সঙ্গে); system animation বন্ধ থাকলে নয়। */
    fun addPressFeedback(view: View) {
        if (!animationsEnabled) return
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.985f).scaleY(0.985f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
            false // click/ripple আগের মতোই চলবে
        }
    }

    /** পত্রিকার accent রঙ (token palette থেকে, sourceId hash অনুযায়ী স্থির)। */
    fun sourceAccent(sourceId: String): Int =
        t.sourceAccents[sourceAccentIndex(sourceId, t.sourceAccents.size)]

    /** ছোট accent বিন্দু (source/বিভাগের পাশে)। */
    fun accentDot(color: Int, sizeDp: Int = 8): View = View(ctx).apply {
        background = circle(color)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { marginEnd = dp(Space.sm) }
    }

    // ---------- লেখা ----------
    fun text(
        s: String, sizeSp: Float, color: Int = t.onSurface,
        weight: Int = Typeface.NORMAL, lineHeight: Float = 1.45f
    ): TextView = TextView(ctx).apply {
        text = s
        textSize = sizeSp * fontScale
        setTextColor(color)
        typeface = typeface(weight)
        setLineSpacing(0f, lineHeight)
        includeFontPadding = true // Bornomala-র মাত্রা/কার যাতে কাটা না পড়ে
    }

    /** TalkBack-এ বোতাম হিসেবে শোনাবে + নির্বাচিত অবস্থা জানাবে। */
    fun markButton(view: View, desc: String, selected: Boolean = false) {
        view.contentDescription = desc
        view.isSelected = selected
        if (Build.VERSION.SDK_INT >= 30) view.stateDescription = if (selected) "নির্বাচিত" else null
        view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
                info.isSelected = selected
            }
        }
    }

    /**
     * নামের আদ্যক্ষর — grapheme cluster ধরে (যুক্তাক্ষর/কার ভাঙবে না),
     * শুরুতে emoji/চিহ্ন থাকলে প্রথম অক্ষর/সংখ্যাটাই নেওয়া হয়।
     */
    fun initialOf(name: String): String {
        val clean = name.trim()
        if (clean.isEmpty()) return "খ"
        val it = BreakIterator.getCharacterInstance()
        it.setText(clean)
        var start = it.first(); var end = it.next()
        var fallback = ""
        while (end != BreakIterator.DONE) {
            val cluster = clean.substring(start, end)
            val first = cluster.firstOrNull()
            if (first != null && (first.isLetter() || first.isDigit())) {
                if (fallback.isEmpty()) fallback = cluster
                // Latin সংক্ষেপ (TBS) হলে প্রথম অক্ষরই; বাংলা হলে পুরো cluster
                return cluster.uppercase()
            }
            start = end; end = it.next()
        }
        return if (fallback.isNotEmpty()) fallback.uppercase() else "খ"
    }

    fun headlineLarge(s: String, color: Int = t.onSurface) = text(s, Type.headlineLarge, color, Typeface.BOLD, 1.35f)
    fun headlineMedium(s: String, color: Int = t.onSurface) = text(s, Type.headlineMedium, color, Typeface.BOLD, 1.38f)
    fun titleLarge(s: String, color: Int = t.onSurface) = text(s, Type.titleLarge, color, Typeface.BOLD, 1.42f)
    fun titleMedium(s: String, color: Int = t.onSurface) = text(s, Type.titleMedium, color, Typeface.BOLD, 1.45f)
    fun titleSmall(s: String, color: Int = t.onSurface) = text(s, Type.titleSmall, color, Typeface.BOLD, 1.45f)
    fun bodyLarge(s: String, color: Int = t.onSurface) = text(s, Type.bodyLarge, color, Typeface.NORMAL, 1.68f)
    fun bodyMedium(s: String, color: Int = t.onSurface) = text(s, Type.bodyMedium, color, Typeface.NORMAL, 1.58f)
    fun bodySmall(s: String, color: Int = t.onSurfaceVariant) = text(s, Type.bodySmall, color, Typeface.NORMAL, 1.55f)
    fun labelLarge(s: String, color: Int = t.onSurface) = text(s, Type.labelLarge, color, Typeface.BOLD, 1.35f)
    fun labelMedium(s: String, color: Int = t.onSurfaceVariant) = text(s, Type.labelMedium, color, Typeface.BOLD, 1.35f)
    fun labelSmall(s: String, color: Int = t.onSurfaceVariant) = text(s, Type.labelSmall, color, Typeface.BOLD, 1.35f)

    // ---------- layout সাহায্য ----------
    fun vbox(padDp: Int = 0): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        if (padDp > 0) setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
    }

    fun hbox(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun lp(
        w: Int = ViewGroup.LayoutParams.MATCH_PARENT,
        h: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0, weight: Float = 0f
    ): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, weight).apply {
        topMargin = dp(top); bottomMargin = dp(bottom)
        marginStart = dp(start); marginEnd = dp(end)
    }

    fun spacer(hDp: Int): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(hDp))
    }

    fun divider(startDp: Int = 0): View = View(ctx).apply {
        setBackgroundColor(t.outlineVariant)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            marginStart = dp(startDp)
        }
    }

    // ---------- আইকন ----------
    /** আইকন সাজসজ্জা — বাংলা বর্ণনা থাকে ধারক বোতাম/সারিতে (ইংরেজি নাম নয়)। */
    fun icon(name: String, color: Int = t.onSurfaceVariant, sizeDp: Int = 24): IconView =
        IconView(ctx, name, color).apply {
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    /** 48dp touch target-সহ আইকন বোতাম। */
    fun iconButton(
        name: String, color: Int = t.onSurfaceVariant, container: Int? = null,
        desc: String, selected: Boolean = false, onClick: () -> Unit
    ): FrameLayout = FrameLayout(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        background = if (container != null) rippleCircle(container, color)
                     else rippleCircle(Color.TRANSPARENT, color)
        isClickable = true; isFocusable = true
        markButton(this, desc, selected)
        addView(icon(name, color, 24).apply {
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
        })
        setOnClickListener { onClick() }
    }

    // ---------- বোতাম (pill, 48dp, labelLarge, ripple) ----------
    private fun baseButton(label: String, fill: Int, fg: Int, stroke: Int?, iconName: String?, onClick: () -> Unit): LinearLayout {
        val row = hbox().apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = if (fill == Color.TRANSPARENT) rippleBg(fill, Shape.full, fg, stroke)
                else cardBackground(fill, Shape.full, stroke, fg)
            if (fill != Color.TRANSPARENT) applySoftShadow(this, 2f)
            isClickable = true; isFocusable = true
            markButton(this, label)
            setOnClickListener { onClick() }
        }
        addPressFeedback(row)
        if (iconName != null) row.addView(icon(iconName, fg, 20).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) }
        })
        row.addView(labelLarge(label, fg).apply {
            gravity = Gravity.CENTER; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        return row
    }

    fun filledButton(label: String, iconName: String? = null, onClick: () -> Unit): LinearLayout =
        baseButton(label, blendColor(t.primary, t.onPrimaryContainer, 0.18f), t.onPrimary, null, iconName, onClick)

    fun tonalButton(label: String, iconName: String? = null, onClick: () -> Unit): LinearLayout =
        baseButton(label, t.primaryContainer, t.onPrimaryContainer, null, iconName, onClick)

    fun outlinedButton(label: String, iconName: String? = null, onClick: () -> Unit): LinearLayout =
        baseButton(label, Color.TRANSPARENT, t.primary, t.outline, iconName, onClick)

    fun textButton(label: String, iconName: String? = null, color: Int = t.primary, onClick: () -> Unit): LinearLayout =
        baseButton(label, Color.TRANSPARENT, color, null, iconName, onClick).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

    // ---------- কার্ড ----------
    /** filled কার্ড: surfaceContainerLow, radius lg, padding 16 */
    fun filledCard(onClick: (() -> Unit)? = null): LinearLayout = vbox(Space.lg).apply {
        background = cardBackground(t.surfaceContainerLow, Shape.lg, t.outlineVariant,
            if (onClick != null) t.primary else null)
        applySoftShadow(this, 1.5f)
        if (onClick != null) { isClickable = true; isFocusable = true; setOnClickListener { onClick() }; addPressFeedback(this) }
    }

    /** outlined কার্ড: surface + outlineVariant, radius lg, padding 16, হালকা elevation */
    fun outlinedCard(onClick: (() -> Unit)? = null): LinearLayout = vbox(Space.lg).apply {
        background = cardBackground(t.surface, Shape.lg, t.outlineVariant,
            if (onClick != null) t.primary else null)
        applySoftShadow(this, 2f)
        if (onClick != null) { isClickable = true; isFocusable = true; setOnClickListener { onClick() }; addPressFeedback(this) }
    }

    // ---------- chip ----------
    /** Filter chip: অন্তত 48dp touch target, pill; নির্বাচিত হলে primaryContainer + check। */
    fun filterChip(label: String, selected: Boolean, onClick: () -> Unit): LinearLayout {
        val fg = if (selected) t.onPrimaryContainer else t.onSurfaceVariant
        val row = hbox().apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(if (selected) 12 else 16), dp(6), dp(16), dp(6))
            background = if (selected) cardBackground(t.primaryContainer, Shape.full, t.outlineVariant, t.onPrimaryContainer)
                         else rippleBg(Color.TRANSPARENT, Shape.full, t.primary, t.outline)
            isClickable = true; isFocusable = true
            markButton(this, label + if (selected) " (নির্বাচিত)" else "", selected)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8); bottomMargin = dp(8) }
            setOnClickListener { onClick() }
        }
        addPressFeedback(row)
        if (selected) row.addView(icon("check", fg, 18).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) }
        })
        row.addView(labelLarge(label, fg).apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        return row
    }

    /** ছোট তথ্য-chip (বিভাগ/সময় ইত্যাদি) */
    fun infoChip(label: String, fill: Int, fg: Int): TextView = labelSmall(label, fg).apply {
        background = cardBackground(fill, Shape.full, t.outlineVariant, null)
        setPadding(dp(10), dp(5), dp(10), dp(5))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) }
    }

    /** পত্রিকার source chip: avatar বৃত্তে আদ্যক্ষর + নাম */
    fun sourceChip(sourceName: String, sourceId: String = sourceName): LinearLayout {
        val accent = sourceAccent(sourceId)
        val row = hbox().apply {
            background = cardBackground(t.surfaceContainerLow, Shape.full, t.outlineVariant, null)
            setPadding(dp(4), dp(4), dp(12), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        }
        row.addView(text(initialOf(sourceName), Type.labelMedium, t.onPrimary, Typeface.BOLD).apply {
            gravity = Gravity.CENTER
            // বাক্স স্থির dp — বড় ফন্টেও আদ্যক্ষর বাক্স ছাড়াবে না
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            background = circle(accent)
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(7) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        row.addView(labelMedium(sourceName, t.onSurface).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        return row
    }

    /** লোগো মার্ক: primary গোলাকার বর্গে "খ" */
    fun logoMark(sizeDp: Int = 40): TextView = text("খ", sizeDp * 0.52f, t.onPrimary, Typeface.BOLD, 1.15f).apply {
        gravity = Gravity.CENTER
        // বাক্স স্থির dp — fontScale বাড়লেও "খ" বাক্সের বাইরে যাবে না
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp * 0.52f)
        contentDescription = "খবরপাতা লোগো"
        background = gradientShape(
            blendColor(t.primary, t.surface, 0.22f),
            blendColor(t.primary, t.onPrimaryContainer, 0.25f), Shape.sm)
        applySoftShadow(this, 2f)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /** বিভাগের শিরোনাম + ঐচ্ছিক action */
    fun sectionHead(title: String, action: String? = null, onAction: (() -> Unit)? = null): LinearLayout {
        val row = hbox().apply { layoutParams = lp(top = Space.xxl, bottom = Space.md) }
        row.addView(View(ctx).apply {
            background = gradientShape(blendColor(t.primary, t.surface, 0.2f), t.primary, Shape.full)
            layoutParams = LinearLayout.LayoutParams(dp(4), dp(24)).apply { marginEnd = dp(Space.md) }
        })
        row.addView(titleLarge(title).apply {
            layoutParams = lp(w = 0, weight = 1f); maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (action != null && onAction != null) {
            row.addView(textButton(action, "chevron", t.primary, onAction))
        }
        return row
    }

    /** খালি অবস্থা: বড় আইকন + শিরোনাম + ব্যাখ্যা + ঐচ্ছিক বোতাম */
    fun emptyState(iconName: String, title: String, desc: String, buttonLabel: String? = null, onButton: (() -> Unit)? = null): LinearLayout {
        val col = vbox().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(Space.xxl), dp(Space.xxxl), dp(Space.xxl), dp(Space.xxxl))
        }
        col.addView(FrameLayout(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(t.primaryContainer, t.surfaceContainerHigh)
            ).apply { shape = GradientDrawable.OVAL; setStroke(dp(1), t.outlineVariant) }
            applySoftShadow(this, 2f)
            layoutParams = LinearLayout.LayoutParams(dp(80), dp(80)).apply { bottomMargin = dp(Space.lg) }
            addView(icon(iconName, t.onSurfaceVariant, 40).apply {
                layoutParams = FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER)
            })
        })
        col.addView(titleMedium(title).apply { gravity = Gravity.CENTER })
        col.addView(bodyMedium(desc, t.onSurfaceVariant).apply {
            gravity = Gravity.CENTER
            layoutParams = lp(top = Space.sm)
        })
        if (buttonLabel != null && onButton != null) {
            col.addView(tonalButton(buttonLabel, null, onButton).apply { layoutParams = lp(top = Space.lg) })
        }
        return col
    }

    /** বিভাগ label: accent বিন্দু + ছোট bold লেখা (editorial তথ্য-স্তরের প্রথম ধাপ)। */
    fun categoryLabel(category: String, color: Int = t.primary): LinearLayout {
        val row = hbox()
        row.addView(accentDot(color))
        row.addView(labelMedium(category, color))
        return row
    }

    /**
     * Shimmer skeleton কার্ড (loading অবস্থা): ধূসর বারগুলো হালকা জ্বলজ্বল করে।
     * System animation বন্ধ থাকলে স্থির বার; view সরলেই animator বন্ধ (leak নয়)।
     */
    fun skeletonCard(hero: Boolean = false): LinearLayout {
        val card = vbox(Space.lg).apply {
            contentDescription = "খবর লোড হচ্ছে"
            background = cardBackground(t.surface, Shape.lg, t.outlineVariant, null)
            applySoftShadow(this, 1.5f)
            layoutParams = lp(bottom = Space.md)
        }
        fun bar(wFraction: Float, hDp: Int, topDp: Int): View = View(ctx).apply {
            background = shape(t.surfaceContainerHigh, Shape.full)
            layoutParams = LinearLayout.LayoutParams(0, dp(hDp)).apply {
                topMargin = dp(topDp)
            }
            post {
                val parentView = parent as? View
                val parentW = if (parentView != null)
                    parentView.width - parentView.paddingLeft - parentView.paddingRight else 0
                if (parentW > 0) {
                    layoutParams = LinearLayout.LayoutParams((parentW * wFraction).toInt(), dp(hDp)).apply {
                        topMargin = dp(topDp)
                    }
                }
            }
        }
        val bars = mutableListOf<View>()
        bars += bar(0.32f, 12, 0)
        bars += bar(0.96f, if (hero) 26 else 18, Space.md)
        bars += bar(0.82f, if (hero) 26 else 18, Space.sm)
        bars += bar(0.64f, 14, Space.md)
        bars += bar(0.45f, 12, Space.lg)
        bars.forEach { card.addView(it) }
        if (animationsEnabled) {
            val animator = ValueAnimator.ofFloat(0.45f, 1f).apply {
                duration = 850
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { anim ->
                    val a = anim.animatedValue as Float
                    bars.forEachIndexed { i, v -> v.alpha = (a - i * 0.07f).coerceIn(0.3f, 1f) }
                }
            }
            card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { animator.start() }
                override fun onViewDetachedFromWindow(v: View) { animator.cancel() }
            })
        }
        return card
    }
}

/**
 * নিজস্ব pull-to-refresh (বড় dependency ছাড়া): ScrollView ওপরে থাকলে নিচে টানলে
 * indicator pill নামে, threshold পার হলে ছাড়লেই refresh। কম RAM ফোনেও হালকা।
 */
class PullRefreshLayout(ctx: Context, private val ui: Ui) : FrameLayout(ctx) {
    var onRefresh: (() -> Unit)? = null
    var refreshing: Boolean = false
        private set
    private var startY = 0f
    private var startX = 0f
    private var pulling = false
    private var gestureRejected = false // আড়াআড়ি gesture: এই টানে pull নয়
    /** App bar-এর প্রকৃত উচ্চতা (px) — indicator এর নিচেই দেখা যাবে। */
    var topInsetPx: Int = 0
        set(value) {
            field = value
            if (!refreshing && !pulling) indicator.translationY = hiddenY()
        }
    private fun hiddenY(): Float = (topInsetPx - ui.dp(56)).toFloat()
    private fun shownY(): Float = (topInsetPx + ui.dp(8)).toFloat()
    private val thresholdPx = ui.dp(72).toFloat()
    private val indicator: LinearLayout
    private val indicatorText: TextView
    private val spinner: android.widget.ProgressBar

    init {
        indicatorText = ui.labelLarge("টেনে ছাড়ুন — খবর হালনাগাদ হবে", ui.t.onPrimaryContainer)
        spinner = android.widget.ProgressBar(ctx).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(ui.t.primary)
            layoutParams = LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)).apply { marginEnd = ui.dp(Space.sm) }
            visibility = View.GONE
        }
        indicator = ui.hbox().apply {
            gravity = Gravity.CENTER
            background = ui.cardBackground(ui.t.primaryContainer, Shape.full, ui.t.outlineVariant, null)
            ui.applySoftShadow(this, 4f)
            setPadding(ui.dp(Space.lg), ui.dp(Space.sm), ui.dp(Space.lg), ui.dp(Space.sm))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
            alpha = 0f
            translationY = hiddenY()
            contentDescription = "খবর হালনাগাদ"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        indicator.addView(spinner)
        indicator.addView(indicatorText)
    }

    override fun onFinishInflate() { super.onFinishInflate() }

    fun attachIndicator() {
        if (indicator.parent == null) addView(indicator)
    }

    fun setRefreshing(value: Boolean) {
        refreshing = value
        spinner.visibility = if (value) View.VISIBLE else View.GONE
        indicatorText.text = if (value) "খবর হালনাগাদ হচ্ছে…" else "টেনে ছাড়ুন — খবর হালনাগাদ হবে"
        if (value) {
            indicator.alpha = 1f
            indicator.announceForAccessibility("খবর হালনাগাদ হচ্ছে")
            indicator.animate().translationY(shownY()).setDuration(160).start()
        } else {
            indicator.animate().alpha(0f).translationY(hiddenY()).setDuration(200).start()
        }
    }

    private fun scrollChild(): View? = (0 until childCount)
        .map { getChildAt(it) }.firstOrNull { it !== indicator }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (refreshing) return false
        val child = scrollChild() ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startY = event.y; startX = event.x; pulling = false; gestureRejected = false }
            MotionEvent.ACTION_MOVE -> {
                if (gestureRejected) return false
                val dy = event.y - startY
                val dx = event.x - startX
                // আড়াআড়ি টান (slider/chip) কখনো pull হিসেবে ধরা হবে না
                if (kotlin.math.abs(dx) > ui.dp(12) && kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                    gestureRejected = true
                    return false
                }
                if (!child.canScrollVertically(-1) && dy > ui.dp(12) && dy > kotlin.math.abs(dx) * 1.5f) {
                    pulling = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { gestureRejected = false }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!pulling) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = (event.y - startY).coerceAtLeast(0f)
                val resisted = dy * 0.45f
                indicator.alpha = (resisted / thresholdPx).coerceIn(0f, 1f)
                indicator.translationY = hiddenY() + resisted.coerceAtMost(thresholdPx + ui.dp(24))
                indicatorText.text = if (resisted >= thresholdPx) "ছাড়ুন — হালনাগাদ হবে"
                                     else "টেনে ছাড়ুন — খবর হালনাগাদ হবে"
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dy = (event.y - startY).coerceAtLeast(0f) * 0.45f
                pulling = false
                if (dy >= thresholdPx && event.actionMasked == MotionEvent.ACTION_UP) {
                    setRefreshing(true)
                    onRefresh?.invoke()
                } else {
                    indicator.animate().alpha(0f).translationY(hiddenY()).setDuration(180).start()
                }
                return true
            }
        }
        return false
    }
}

/** Material ধাঁচের switch — track/thumb token রঙে, চাপলে slide animation। */
class MaterialSwitch(ctx: Context, private val t: ColorTokens, initial: Boolean) : View(ctx) {
    var checked: Boolean = initial
        private set
    var onChange: ((Boolean) -> Unit)? = null
    /** TalkBack লেবেল (যেমন "ছবি দেখান") — অবস্থাসহ শোনাবে। */
    var switchLabel: String = "সুইচ"
        set(value) { field = value; updateDescription() }
    private var thumbPos = if (initial) 1f else 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = true; isFocusable = true
        updateDescription()
    }

    private fun updateDescription() {
        contentDescription = "$switchLabel: " + if (checked) "চালু" else "বন্ধ"
        if (Build.VERSION.SDK_INT >= 30) stateDescription = if (checked) "চালু" else "বন্ধ"
    }

    override fun performClick(): Boolean {
        checked = !checked
        updateDescription()
        animateThumb()
        onChange?.invoke(checked)
        return super.performClick()
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = checked
    }

    private fun animateThumb() {
        val from = thumbPos
        val to = if (checked) 1f else 0f
        val start = System.currentTimeMillis()
        val step = object : Runnable {
            override fun run() {
                val k = ((System.currentTimeMillis() - start) / 180f).coerceIn(0f, 1f)
                thumbPos = from + (to - from) * k
                invalidate()
                if (k < 1f) postOnAnimation(this)
            }
        }
        postOnAnimation(step)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val d = resources.displayMetrics.density
        setMeasuredDimension((52 * d).toInt(), (48 * d).toInt()) // 48dp touch target
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val trackW = 52 * d; val trackH = 32 * d
        val top = (height - trackH) / 2f
        val track = RectF(0f, top, trackW, top + trackH)
        paint.style = Paint.Style.FILL
        paint.color = if (checked) t.primary else t.surfaceContainerHigh
        canvas.drawRoundRect(track, trackH / 2, trackH / 2, paint)
        if (!checked) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * d
            paint.color = t.outline
            canvas.drawRoundRect(track, trackH / 2, trackH / 2, paint)
            paint.style = Paint.Style.FILL
        }
        val thumbR = (if (checked) 12f else 8f) * d
        val cx = 16 * d + thumbPos * 20 * d
        paint.color = if (checked) t.onPrimary else t.outline
        canvas.drawCircle(cx, height / 2f, thumbR, paint)
        if (checked) { // thumb-এর ভিতরে check
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * d
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = t.onPrimaryContainer
            val p = Path()
            p.moveTo(cx - 4 * d, height / 2f)
            p.lineTo(cx - 1 * d, height / 2f + 3.5f * d)
            p.lineTo(cx + 4.5f * d, height / 2f - 3.5f * d)
            canvas.drawPath(p, paint)
        }
    }
}

/** Chip সাজানোর wrap layout (জেলা/বিষয় বাছাইয়ে)। */
class FlowLayout(ctx: Context) : ViewGroup(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec)
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            measureChild(child, widthMeasureSpec, heightMeasureSpec)
            val lp = child.layoutParams as? MarginLayoutParams
            val cw = child.measuredWidth + (lp?.marginStart ?: 0) + (lp?.marginEnd ?: 0)
            val ch = child.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
            if (x + cw > maxW && x > 0) { x = 0; y += rowH; rowH = 0 }
            x += cw; rowH = maxOf(rowH, ch)
        }
        setMeasuredDimension(maxW, y + rowH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val lp = child.layoutParams as? MarginLayoutParams
            val ms = lp?.marginStart ?: 0; val me = lp?.marginEnd ?: 0
            val mt = lp?.topMargin ?: 0; val mb = lp?.bottomMargin ?: 0
            val cw = child.measuredWidth + ms + me
            val ch = child.measuredHeight + mt + mb
            if (x + cw > maxW && x > 0) { x = 0; y += rowH; rowH = 0 }
            child.layout(x + ms, y + mt, x + ms + child.measuredWidth, y + mt + child.measuredHeight)
            x += cw; rowH = maxOf(rowH, ch)
        }
    }

    override fun generateLayoutParams(attrs: android.util.AttributeSet?): LayoutParams =
        MarginLayoutParams(context, attrs)
    override fun generateDefaultLayoutParams(): LayoutParams =
        MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun checkLayoutParams(p: LayoutParams?): Boolean = p is MarginLayoutParams
    override fun generateLayoutParams(p: LayoutParams?): LayoutParams = MarginLayoutParams(p)
}

/**
 * Canvas-আঁকা vector আইকন — 24dp grid, 2dp stroke, round cap/join, একই স্টাইল সবখানে।
 * Emoji/চিহ্ন আইকন ব্যবহার হয় না।
 */
class IconView(ctx: Context, private val name: String, private val color: Int) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height) / 24f // 24 grid -> px
        paint.color = color
        paint.strokeWidth = 2f * s
        fillPaint.color = color
        fun x(v: Float) = v * s
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) = canvas.drawLine(x(x1), x(y1), x(x2), x(y2), paint)
        fun circle(cx: Float, cy: Float, r: Float, filled: Boolean = false) =
            canvas.drawCircle(x(cx), x(cy), x(r), if (filled) fillPaint else paint)
        fun rect(l: Float, t: Float, r: Float, b: Float, rad: Float = 0f, filled: Boolean = false) {
            val rf = RectF(x(l), x(t), x(r), x(b))
            if (rad > 0) canvas.drawRoundRect(rf, x(rad), x(rad), if (filled) fillPaint else paint)
            else canvas.drawRect(rf, if (filled) fillPaint else paint)
        }
        fun path(filled: Boolean = false, build: Path.() -> Unit) {
            val p = Path(); p.build()
            if (filled) { p.close(); canvas.drawPath(p, fillPaint) } else canvas.drawPath(p, paint)
        }
        fun move(p: Path, px: Float, py: Float) = p.moveTo(x(px), x(py))
        fun to(p: Path, px: Float, py: Float) = p.lineTo(x(px), x(py))

        when (name) {
            "menu" -> { line(4f, 7f, 20f, 7f); line(4f, 12f, 20f, 12f); line(4f, 17f, 20f, 17f) }
            "back" -> path { move(this, 19f, 12f); to(this, 5f, 12f); move(this, 11f, 6f); to(this, 5f, 12f); to(this, 11f, 18f) }
            "search" -> { circle(11f, 11f, 7f); line(16.5f, 16.5f, 21f, 21f) }
            "refresh" -> {
                path { move(this, 20f, 12f); arcTo(RectF(x(4f), x(4f), x(20f), x(20f)), 0f, 300f) }
                path { move(this, 20f, 4f); to(this, 20f, 9f); to(this, 15f, 9f) }
            }
            "home" -> path { move(this, 4f, 11f); to(this, 12f, 4f); to(this, 20f, 11f); move(this, 6f, 9.5f); to(this, 6f, 20f); to(this, 18f, 20f); to(this, 18f, 9.5f); move(this, 10f, 20f); to(this, 10f, 14f); to(this, 14f, 14f); to(this, 14f, 20f) }
            "clock" -> { circle(12f, 12f, 8.5f); path { move(this, 12f, 7.5f); to(this, 12f, 12f); to(this, 15.5f, 14f) } }
            "grid" -> { rect(4f, 4f, 10.5f, 10.5f, 2f); rect(13.5f, 4f, 20f, 10.5f, 2f); rect(4f, 13.5f, 10.5f, 20f, 2f); rect(13.5f, 13.5f, 20f, 20f, 2f) }
            "bookmark" -> path { move(this, 7f, 4f); to(this, 17f, 4f); to(this, 17f, 20f); to(this, 12f, 16f); to(this, 7f, 20f); close() }
            "bookmarkFilled" -> path(filled = true) { move(this, 7f, 4f); to(this, 17f, 4f); to(this, 17f, 20f); to(this, 12f, 16f); to(this, 7f, 20f) }
            "person" -> { circle(12f, 8f, 4f); path { move(this, 4.5f, 20.5f); arcTo(RectF(x(4.5f), x(13f), x(19.5f), x(28f)), 180f, 180f) } }
            "settings" -> {
                circle(12f, 12f, 3.2f)
                for (a in 0 until 8) {
                    val ang = Math.toRadians(a * 45.0)
                    line(12f + 6.2f * kotlin.math.cos(ang).toFloat(), 12f + 6.2f * kotlin.math.sin(ang).toFloat(),
                         12f + 8.6f * kotlin.math.cos(ang).toFloat(), 12f + 8.6f * kotlin.math.sin(ang).toFloat())
                }
            }
            "share" -> {
                circle(6f, 12f, 2.6f); circle(17.5f, 5.5f, 2.6f); circle(17.5f, 18.5f, 2.6f)
                line(8.4f, 10.8f, 15.2f, 6.7f); line(8.4f, 13.2f, 15.2f, 17.3f)
            }
            "check" -> path { move(this, 5f, 12.5f); to(this, 10f, 17.5f); to(this, 19f, 6.5f) }
            "close" -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
            "chevron" -> path { move(this, 9f, 5f); to(this, 16f, 12f); to(this, 9f, 19f) }
            "sun" -> {
                circle(12f, 12f, 4f)
                for (a in 0 until 8) {
                    val ang = Math.toRadians(a * 45.0)
                    line(12f + 6.4f * kotlin.math.cos(ang).toFloat(), 12f + 6.4f * kotlin.math.sin(ang).toFloat(),
                         12f + 8.8f * kotlin.math.cos(ang).toFloat(), 12f + 8.8f * kotlin.math.sin(ang).toFloat())
                }
            }
            "moon" -> path { move(this, 20f, 14.5f); arcTo(RectF(x(4f), x(3.5f), x(20.5f), x(20f)), 55f, 250f); arcTo(RectF(x(9f), x(2.5f), x(22f), x(15.5f)), 115f, -215f) }
            "contrast" -> {
                circle(12f, 12f, 8.5f)
                path(filled = true) { move(this, 12f, 3.5f); arcTo(RectF(x(3.5f), x(3.5f), x(20.5f), x(20.5f)), -90f, 180f) }
            }
            "newspaper" -> {
                rect(3.5f, 5f, 17f, 19f, 2f)
                path { move(this, 17f, 9f); to(this, 20.5f, 9f); to(this, 20.5f, 17f); arcTo(RectF(x(17f), x(15.5f), x(20.5f), x(19f)), 0f, 90f) }
                line(6.5f, 9f, 14f, 9f); line(6.5f, 12.5f, 14f, 12.5f); line(6.5f, 16f, 11f, 16f)
            }
            "location" -> {
                path { move(this, 12f, 21f); cubicTo(x(12f), x(21f), x(5f), x(15.5f), x(5f), x(10f)); arcTo(RectF(x(5f), x(3f), x(19f), x(17f)), 180f, 180f); cubicTo(x(19f), x(15.5f), x(12f), x(21f), x(12f), x(21f)) }
                circle(12f, 10f, 2.8f)
            }
            "tag" -> {
                path { move(this, 4f, 4f); to(this, 13f, 4f); to(this, 20f, 11f); to(this, 11f, 20f); to(this, 4f, 13f); close() }
                circle(8.5f, 8.5f, 1.6f, filled = true)
            }
            "block" -> { circle(12f, 12f, 8.5f); line(6f, 6f, 18f, 18f) }
            "key" -> {
                circle(8f, 15f, 4.5f)
                path { move(this, 11.2f, 11.8f); to(this, 20f, 3f); move(this, 16.5f, 6.5f); to(this, 19.5f, 9.5f); move(this, 14f, 9f); to(this, 16.5f, 11.5f) }
            }
            "info" -> { circle(12f, 12f, 8.5f); line(12f, 11f, 12f, 16.5f); circle(12f, 7.8f, 1.1f, filled = true) }
            "logout" -> {
                path { move(this, 15f, 4f); to(this, 7f, 4f); arcTo(RectF(x(4.5f), x(4f), x(9.5f), x(9f)), -90f, -90f); to(this, 4.5f, 17f); arcTo(RectF(x(4.5f), x(15f), x(9.5f), x(20f)), 180f, -90f); to(this, 15f, 20f) }
                path { move(this, 10f, 12f); to(this, 20f, 12f); move(this, 16f, 8f); to(this, 20f, 12f); to(this, 16f, 16f) }
            }
            "external" -> {
                path { move(this, 14f, 4f); to(this, 20f, 4f); to(this, 20f, 10f); move(this, 20f, 4f); to(this, 11f, 13f) }
                path { move(this, 19f, 14f); to(this, 19f, 19f); arcTo(RectF(x(17f), x(17f), x(19f), x(20f)), 0f, 90f); to(this, 6f, 20f); arcTo(RectF(x(4f), x(17f), x(7f), x(20f)), 90f, 90f); to(this, 4f, 7f); arcTo(RectF(x(4f), x(4f), x(7f), x(7f)), 180f, 90f); to(this, 10f, 4f) }
            }
            "sort" -> {
                line(5f, 7f, 15f, 7f); line(5f, 12f, 11f, 12f); line(5f, 17f, 8f, 17f)
                path { move(this, 17f, 4f); to(this, 17f, 17f); move(this, 13.5f, 13.5f); to(this, 17f, 17f); to(this, 20.5f, 13.5f) }
            }
            "history" -> {
                path { move(this, 4.5f, 12f); arcTo(RectF(x(4.5f), x(4.5f), x(19.5f), x(19.5f)), 180f, 300f) }
                path { move(this, 4f, 5f); to(this, 4.5f, 10f); to(this, 9.5f, 9f) }
                path { move(this, 12f, 8.5f); to(this, 12f, 12f); to(this, 15f, 14f) }
            }
            "plus" -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
            "image" -> {
                rect(3.5f, 5f, 20.5f, 19f, 2.5f)
                circle(8.5f, 10f, 1.8f)
                path { move(this, 4.5f, 17.5f); to(this, 10f, 12f); to(this, 14f, 15.5f); to(this, 17f, 13f); to(this, 19.5f, 15.5f) }
            }
            "zap" -> path(filled = true) { move(this, 13f, 3f); to(this, 5f, 13.5f); to(this, 11f, 13.5f); to(this, 9.5f, 21f); to(this, 19f, 10f); to(this, 12.8f, 10f) }
            "compare" -> {
                rect(3.5f, 5f, 10.5f, 19f, 2f); rect(13.5f, 5f, 20.5f, 19f, 2f)
                line(6f, 9f, 8f, 9f); line(6f, 12.5f, 8f, 12.5f); line(16f, 9f, 18f, 9f); line(16f, 12.5f, 18f, 12.5f)
            }
            "text" -> { line(5f, 6f, 19f, 6f); line(5f, 11f, 19f, 11f); line(5f, 16f, 13f, 16f) }
            "globe" -> {
                circle(12f, 12f, 8.5f)
                line(3.5f, 12f, 20.5f, 12f)
                path { move(this, 12f, 3.5f); cubicTo(x(8.5f), x(7f), x(8.5f), x(17f), x(12f), x(20.5f)); cubicTo(x(15.5f), x(17f), x(15.5f), x(7f), x(12f), x(3.5f)) }
            }
            else -> circle(12f, 12f, 8f)
        }
    }
}
