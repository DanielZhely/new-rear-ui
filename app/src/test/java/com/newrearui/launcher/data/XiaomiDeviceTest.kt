package com.newrearui.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XiaomiDeviceTest {

    @Test
    fun detectsAllFourModelsByMarketName() {
        assertEquals(
            XiaomiRearModel.XIAOMI_17_PRO,
            XiaomiDevice.detect(listOf("Xiaomi 17 Pro"), "25098PN5AC", "pandora"),
        )
        assertEquals(
            XiaomiRearModel.XIAOMI_17_PRO_MAX,
            XiaomiDevice.detect(listOf("Xiaomi 17 Pro Max"), "2509FPN0BC", "popsicle"),
        )
        assertEquals(
            XiaomiRearModel.XIAOMI_18_PRO,
            XiaomiDevice.detect(listOf("Xiaomi 18 Pro"), "2609BPN61G", "hongkong"),
        )
        assertEquals(
            XiaomiRearModel.XIAOMI_18_PRO_MAX,
            XiaomiDevice.detect(listOf("Xiaomi 18 Pro Max"), "2611FPNFAG", "madrid"),
        )
    }

    @Test
    fun detectsAllFourModelsByModelNumberAndCodenameFallback() {
        assertEquals(
            XiaomiRearModel.XIAOMI_17_PRO,
            XiaomiDevice.detect(emptyList(), "25098PN5AG", "unknown"),
        )
        assertEquals(
            XiaomiRearModel.XIAOMI_17_PRO_MAX,
            XiaomiDevice.detect(emptyList(), "2509FPN0BC", "unknown"),
        )
        assertEquals(
            XiaomiRearModel.XIAOMI_18_PRO,
            XiaomiDevice.detect(emptyList(), "2609BPN61C", "unknown"),
        )
        assertEquals(
            XiaomiRearModel.XIAOMI_18_PRO_MAX,
            XiaomiDevice.detect(emptyList(), "2611FPNFAI", "unknown"),
        )
        assertEquals(
            XiaomiRearModel.XIAOMI_18_PRO_MAX,
            XiaomiDevice.detect(emptyList(), "unknown", "madrid"),
        )
        assertEquals(
            XiaomiRearModel.XIAOMI_18_PRO,
            XiaomiDevice.detect(emptyList(), "unknown", "hongkong"),
        )
        assertEquals(
            XiaomiRearModel.XIAOMI_17_PRO_MAX,
            XiaomiDevice.detect(emptyList(), "unknown", "popsicle"),
        )
        assertEquals(
            XiaomiRearModel.UNKNOWN,
            XiaomiDevice.detect(emptyList(), "Pixel 9", "tokay"),
        )
    }

    @Test
    fun selectsPreviewLensSetPerModel() {
        assertEquals(
            XiaomiDevice.PreviewLensSet.XIAOMI_17_PRO,
            XiaomiDevice.previewLensSet(XiaomiRearModel.XIAOMI_17_PRO),
        )
        assertEquals(
            XiaomiDevice.PreviewLensSet.XIAOMI_17_PRO_MAX,
            XiaomiDevice.previewLensSet(XiaomiRearModel.XIAOMI_17_PRO_MAX),
        )
        assertEquals(
            XiaomiDevice.PreviewLensSet.XIAOMI_18_PRO_MAX,
            XiaomiDevice.previewLensSet(XiaomiRearModel.XIAOMI_18_PRO_MAX),
        )
        assertEquals(
            XiaomiDevice.PreviewLensSet.XIAOMI_17_PRO_MAX,
            XiaomiDevice.previewLensSet(XiaomiRearModel.XIAOMI_18_PRO),
        )
        assertTrue(XiaomiDevice.use18ProMaxPreviewLenses(XiaomiRearModel.XIAOMI_18_PRO_MAX))
        assertFalse(XiaomiDevice.use18ProMaxPreviewLenses(XiaomiRearModel.XIAOMI_17_PRO_MAX))
        assertFalse(XiaomiDevice.use18ProMaxPreviewLenses(XiaomiRearModel.XIAOMI_17_PRO))
        assertFalse(XiaomiDevice.use18ProMaxPreviewLenses(XiaomiRearModel.XIAOMI_18_PRO))
        assertFalse(XiaomiDevice.use18ProMaxPreviewLenses(XiaomiRearModel.UNKNOWN))
    }
}
