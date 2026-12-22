package com.fahadali.oneos.ui

import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView
import com.fahadali.oneos.R
import com.fahadali.oneos.core.model.ArtworkFraming
import com.fahadali.oneos.core.model.ImageRef
import com.fahadali.oneos.core.model.SystemFamily

/** The original exports, with ordinary full-bleed image cropping and per-OS focus points. */
class OsArtworkView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : AppCompatImageView(context, attrs) {
    private var artwork = 0
    private var rendered = 0
    private var family = SystemFamily.COLOROS
    private var hyperOsGlobal = false
    private var evox = false
    private var android18 = false
    internal val artworkFamily: SystemFamily get() = family
    init {
        scaleType = ScaleType.CENTER_CROP
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundResource(R.drawable.catalog_card_bg)
        foreground = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, R.drawable.catalog_card_outline)
        clipToOutline = true
    }
    // 0.5.27: HyperOS 4 Global has its own artwork ("Global" on it), apart from the Xiaomi 18 Fold build's.
    // 0.5.42: ColorOS 17 for tablets is in the OxygenOS family (its data) but shows ColorOS's artwork and header.
    // 0.5.56: Evolution X (Pixel family for its data) has its own artwork and header.
    fun bind(image: ImageRef?) = bindArtwork(if (image?.id == com.fahadali.oneos.core.model.Images.ID_HYPEROS_HONGKONG) R.drawable.os_hyperos_global
        else if (image?.id == com.fahadali.oneos.core.model.Images.ID_EVOX_GARNET) R.drawable.os_evox
        else if (image?.id == com.fahadali.oneos.core.model.Images.ID_ANDROID18_GSI) R.drawable.os_android18
        else if (image?.id == com.fahadali.oneos.core.model.Images.ID_PIXEL18_PANTHER) R.drawable.os_pixel18
        else if (image?.id == com.fahadali.oneos.core.model.Images.ID_OXYGEN17_PAD) R.drawable.os_coloros else when (image?.family) {
        SystemFamily.PIXEL -> R.drawable.os_pixel
        SystemFamily.PIXELOS -> R.drawable.os_pixelos
        SystemFamily.HYPEROS -> R.drawable.os_hyperos
        SystemFamily.NOTHING -> R.drawable.os_nothing
        SystemFamily.INFINITYX -> R.drawable.os_infinity
        SystemFamily.OXYGENOS -> R.drawable.os_oxygenos
        SystemFamily.ORIGINOS -> R.drawable.os_originos
        SystemFamily.LINEAGE -> R.drawable.os_lineage
        SystemFamily.ONEUI -> R.drawable.os_oneui
        else -> R.drawable.os_coloros
    })
    fun bindArtwork(resource: Int) {
        if (artwork == resource) return
        artwork = resource
        hyperOsGlobal = resource == R.drawable.os_hyperos_global
        evox = resource == R.drawable.os_evox
        android18 = resource == R.drawable.os_android18 || resource == R.drawable.os_pixel18
        family = when (resource) {
            R.drawable.os_hyperos, R.drawable.os_hyperos_global -> SystemFamily.HYPEROS
            R.drawable.os_nothing -> SystemFamily.NOTHING
            R.drawable.os_infinity -> SystemFamily.INFINITYX
            R.drawable.os_pixel, R.drawable.os_evox, R.drawable.os_android18, R.drawable.os_pixel18 -> SystemFamily.PIXEL
            R.drawable.os_pixelos -> SystemFamily.PIXELOS
            R.drawable.os_oxygenos -> SystemFamily.OXYGENOS
            R.drawable.os_originos -> SystemFamily.ORIGINOS
            R.drawable.os_lineage -> SystemFamily.LINEAGE
            R.drawable.os_oneui -> SystemFamily.ONEUI
            else -> SystemFamily.COLOROS
        }
        frame()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); frame() }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Thin/wide qualifiers share the same resource ID. Reload its drawable
        // after a display change even if this view survives the configuration.
        rendered = 0
        frame()
    }
    private fun frame() {
        if (artwork == 0) return
        // iOS 27's and macOS 27's artworks have no header crop of their own: they are shown whole (centre crop) on their pages too.
        val header = artwork != R.drawable.os_oneios && artwork != R.drawable.os_onemacos &&
            tag?.toString()?.startsWith("heading") == true && height > 0 && width.toFloat() / height > .8f
        val resource = if (!header) artwork else if (hyperOsGlobal) R.drawable.os_hyperos_global_header else if (evox) R.drawable.os_evox_header else if (android18) (if (artwork == R.drawable.os_pixel18) R.drawable.os_pixel18_header else R.drawable.os_android18_header) else when (family) {
            SystemFamily.HYPEROS -> R.drawable.os_hyperos_header
            SystemFamily.NOTHING -> R.drawable.os_nothing_header
            SystemFamily.INFINITYX -> R.drawable.os_infinity_header
            SystemFamily.PIXEL -> R.drawable.os_pixel_header
            SystemFamily.PIXELOS -> R.drawable.os_pixelos_header
            SystemFamily.OXYGENOS -> R.drawable.os_oxygenos_header
            SystemFamily.ORIGINOS -> R.drawable.os_originos_header
            SystemFamily.LINEAGE -> R.drawable.os_lineage_header
            SystemFamily.ONEUI -> R.drawable.os_oneui_header
            else -> R.drawable.os_coloros_header
        }
        if (rendered != resource) { rendered = resource; setImageResource(resource) }
        if (!header) { scaleType = ScaleType.CENTER_CROP; return }
        val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return
        scaleType = ScaleType.MATRIX
        val bottom = if (tag == "heading_progress") minOf(112 * resources.displayMetrics.density, height * .30f) else 0f
        val crop = ArtworkFraming.transform(family, bitmap.width, bitmap.height, width, height, bottom, hyperOsGlobal, evox, android18)
        imageMatrix = Matrix().apply { setScale(crop.scale, crop.scale); postTranslate(crop.x, crop.y) }
    }
}
