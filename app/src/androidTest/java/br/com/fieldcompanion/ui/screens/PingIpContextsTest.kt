package br.com.fieldcompanion.ui.screens

import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.fieldcompanion.data.model.DeviceIp
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PingIpContextsTest {
    @Test fun repeatedAddressesIdentifyNamedAndGlobalRoutingTables() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val english = Configuration(context.resources.configuration).apply { setLocale(Locale.US) }
        val resources = context.createConfigurationContext(english).resources
        fun ip(id: Long, vrfId: Long?) = DeviceIp(
            id, "192.0.2.2", isPrimary = id == 2L, vrf = vrfId?.let { DeviceIp.Vrf(it, "Branch") },
        )
        val global = ip(7, null)
        val primary = ip(2, 12)
        val ips = listOf(primary, ip(9, 11), global, DeviceIp(5, "192.0.2.5", false))
        assertEquals(
            mapOf(2L to "VRF Branch (#12)", 9L to "VRF Branch (#11)", 7L to "Global routing table"),
            pingIpContexts(resources, ips),
        )
        assertEquals(
            mapOf(
                2L to "VRF Branch (#12) · IP #2",
                8L to "VRF Branch (#12) · IP #8",
                7L to "Global routing table · IP #7",
                6L to "Global routing table · IP #6",
            ),
            pingIpContexts(resources, listOf(primary, ip(8, 12), global, ip(6, null))),
        )
    }
}
