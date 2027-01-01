package com.newrearui.launcher.data

import android.os.Build
import java.util.Locale

enum class XiaomiRearModel(val displayName: String) {
    XIAOMI_17_PRO("Xiaomi 17 Pro"),
    XIAOMI_17_PRO_MAX("Xiaomi 17 Pro Max"),
    XIAOMI_18_PRO("Xiaomi 18 Pro"),
    XIAOMI_18_PRO_MAX("Xiaomi 18 Pro Max"),
    UNKNOWN("Unknown"),
}

/**
 * Detects which supported Xiaomi rear-screen flagship the app is running on
 * (17 Pro, 17 Pro Max, 18 Pro, or 18 Pro Max) via market-name system properties,
 * model numbers, and device codenames.
 */
object XiaomiDevice {

    private val MARKET_NAME_PROPS = arrayOf(
        "ro.product.marketname",
        "ro.product.odm.marketname",
        "ro.product.vendor.marketname",
        "ro.product.system.marketname",
    )

    private val detected: XiaomiRearModel by lazy {
        val marketNames = MARKET_NAME_PROPS.mapNotNull { prop ->
            readSystemProperty(prop).takeIf { it.isNotBlank() }
        }
        detect(
            marketNames = marketNames,
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            product = Build.PRODUCT.orEmpty(),
        )
    }

    fun current(): XiaomiRearModel = detected

    enum class PreviewLensSet {
        XIAOMI_17_PRO,
        XIAOMI_17_PRO_MAX,
        XIAOMI_18_PRO_MAX,
    }

    /** Which physical rear camera lens artwork to render in the front preview. */
    fun previewLensSet(model: XiaomiRearModel = current()): PreviewLensSet = when (model) {
        XiaomiRearModel.XIAOMI_17_PRO -> PreviewLensSet.XIAOMI_17_PRO
        XiaomiRearModel.XIAOMI_18_PRO,
        XiaomiRearModel.XIAOMI_18_PRO_MAX -> PreviewLensSet.XIAOMI_18_PRO_MAX
        else -> PreviewLensSet.XIAOMI_17_PRO_MAX
    }

    /** Whether the front-screen preview should render the Xiaomi 18 Pro / 18 Pro Max camera lenses. */
    fun use18ProMaxPreviewLenses(model: XiaomiRearModel = current()): Boolean =
        model == XiaomiRearModel.XIAOMI_18_PRO || model == XiaomiRearModel.XIAOMI_18_PRO_MAX

    internal fun detect(
        marketNames: List<String>,
        model: String,
        device: String,
        product: String = "",
    ): XiaomiRearModel {
        val names = (marketNames + model).map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        for (name in names) {
            when {
                "18 pro max" in name -> return XiaomiRearModel.XIAOMI_18_PRO_MAX
                "18 pro" in name -> return XiaomiRearModel.XIAOMI_18_PRO
                "17 pro max" in name -> return XiaomiRearModel.XIAOMI_17_PRO_MAX
                "17 pro" in name -> return XiaomiRearModel.XIAOMI_17_PRO
            }
        }

        val upperModel = model.trim().uppercase(Locale.ROOT)
        when {
            upperModel.startsWith("2611FPNFA") -> return XiaomiRearModel.XIAOMI_18_PRO_MAX
            upperModel.startsWith("2609BPN61") -> return XiaomiRearModel.XIAOMI_18_PRO
            upperModel.startsWith("2509FPN0B") -> return XiaomiRearModel.XIAOMI_17_PRO_MAX
            upperModel.startsWith("25098PN5A") -> return XiaomiRearModel.XIAOMI_17_PRO
        }

        val codenames = listOf(device, product).map { it.trim().lowercase(Locale.ROOT) }
        for (code in codenames) {
            when {
                code == "madrid" || code.startsWith("madrid_") -> return XiaomiRearModel.XIAOMI_18_PRO_MAX
                code == "hongkong" || code.startsWith("hongkong_") -> return XiaomiRearModel.XIAOMI_18_PRO
                code == "popsicle" || code.startsWith("popsicle_") -> return XiaomiRearModel.XIAOMI_17_PRO_MAX
                code == "pandora" || code.startsWith("pandora_") -> return XiaomiRearModel.XIAOMI_17_PRO
            }
        }

        return XiaomiRearModel.UNKNOWN
    }

    private fun readSystemProperty(key: String): String = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        sp.getMethod("get", String::class.java, String::class.java).invoke(null, key, "") as? String ?: ""
    }.getOrDefault("")
}
