package com.salt.video

import org.junit.Assert.*
import org.junit.Test

class HdrPolicyTest {
    private val dolby = VideoVariant(0, 0, DynamicRange.DOLBY, true)
    private val hlg = VideoVariant(0, 1, DynamicRange.HLG, false)
    private val sdr = VideoVariant(1, 0, DynamicRange.SDR, false)
    private val variants = listOf(dolby, hlg, sdr)

    @Test fun preferCompatibleVariantInSelectedGroup() {
        val policy = HdrPolicy(true, setOf(DynamicRange.HLG))
        assertEquals(listOf(hlg), policy.overrideCandidates(variants))
        assertTrue(policy.toneMap(DynamicRange.DOLBY))
        assertFalse(policy.toneMap(DynamicRange.HLG))
    }

    @Test fun preferSdrAcrossGroupsWhenHdrIsOffOrUnavailable() {
        for (policy in listOf(HdrPolicy(false, setOf(DynamicRange.DOLBY)), HdrPolicy(true, emptySet()))) {
            assertEquals(listOf(sdr), policy.overrideCandidates(variants))
            assertTrue(policy.toneMap(null))
            assertTrue(policy.overrideCandidates(listOf(dolby)).isEmpty())
            assertTrue(policy.description(DynamicRange.DOLBY).contains("系统处理"))
        }
    }

    @Test fun unknownDisplayIsNotTreatedAsSdrOnly() {
        val policy = HdrPolicy(true, null)
        assertTrue(policy.overrideCandidates(variants).isEmpty())
        assertFalse(policy.toneMap(DynamicRange.HLG))
        assertTrue(policy.description(DynamicRange.PQ).contains("未知"))
    }

    @Test fun preserveCompatibleAdaptiveSelection() {
        val policy = HdrPolicy(true, setOf(DynamicRange.DOLBY, DynamicRange.HLG))
        assertTrue(policy.overrideCandidates(variants).isEmpty())
        assertTrue(policy.overrideCandidates(emptyList()).isEmpty())
        assertFalse(policy.toneMap(DynamicRange.DOLBY))
    }
}
