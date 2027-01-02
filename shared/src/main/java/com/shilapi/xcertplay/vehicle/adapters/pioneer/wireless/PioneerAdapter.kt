package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless


internal data class PairedDevice(val native: Any, val name: String, val address: String, val handle: Int) {
    override fun toString() = "$name · $address"
}

/** 使用车机启动类路径中的 SDK；查询及显式实验用 profile 连接；后者会改变厂商连接状态机。 */
internal class PioneerAdapter {
    private fun <T> bounded(name: String, action: () -> T): T =
        PioneerVendorCalls.shared.call("sdk-$name", action)
    private var type: Class<*>? = null
    private var adapter: Any? = null
    fun initialize() {
        type = Class.forName("jp.pioneer.ceam.bluetooth.BluetoothAdapter")
        adapter = bounded("getDefaultAdapter") { type!!.getMethod("getDefaultAdapter").invoke(null) }
            ?: error("先锋适配器为空")
    }
    fun query(name: String): Any? = bounded(name) { type!!.getMethod(name).invoke(adapter) }
    fun query(name: String, device: PairedDevice): Any? =
        bounded(name) { type!!.getMethod(name, device.native.javaClass).invoke(adapter, device.native) }
    fun isConnected(device: PairedDevice): Boolean {
        val connected=checkNotNull(type).getField("STATE_CONNECTED").getInt(null)
        val state=(query("getConnectionState",device) as? Number)?.toInt()
            ?: error("先锋蓝牙连接状态不可用")
        return state==connected
    }
    fun requireConnected(device: PairedDevice) = PioneerBluetoothLink.requireConnected(this,device)
    fun connectProfiles(device: PairedDevice, mask: Int): Boolean =
        applyProfiles(device, mask, "connectProfile")

    /** On CEAM disconnectProfile takes the list to KEEP and persists it. */
    fun retainProfiles(device: PairedDevice, mask: Int): Boolean {
        require(mask != 0)
        return applyProfiles(device, mask, "disconnectProfile")
    }

    fun phoneIdle(): Boolean = bounded("phoneIdle") {
        val phone = Class.forName("jp.pioneer.ceam.bluetooth.BluetoothTelephony")
        val hfp = phone.getMethod("getHfp").invoke(null) ?: return@bounded false
        val info = phone.getMethod("getCallInfo").invoke(hfp) ?: return@bounded false
        val fields = info.javaClass
        fields.getField("mcount").getInt(info) == 0 &&
            fields.getField("mCallstatus").getInt(info) == fields.getField("IDLE").getInt(null)
    }

    private fun applyProfiles(device: PairedDevice, mask: Int, operation: String): Boolean {
        check(mask and 0xff.inv() == 0) { "未知 profile 位，不能无损回写" }
        val mapping = listOf(107 to HFP, 108 to A2DP, 109 to 4, 113 to 8,
            112 to 16, 111 to 32, 110 to 64, 114 to PioneerAppleSerialProfilePolicy.APPLE_SERIAL_BIT)
        val pack = type!!.getDeclaredMethod("profilePackage", List::class.java).apply { isAccessible = true }
        mapping.forEach { (profile, bit) ->
            check((pack.invoke(adapter, listOf(profile)) as Number).toInt() == bit) { "运行时 SDK profile 映射与固件证据不符" }
        }
        val profiles = mapping.filter { mask and it.second != 0 }.map { it.first }
        val method = type!!.getDeclaredMethod(operation, device.native.javaClass, List::class.java)
            .apply { isAccessible = true }
        return bounded(operation) { method.invoke(adapter, device.native, profiles) == true }
    }
    fun paired(): List<PairedDevice> = (query("getBondedDevices") as? List<*>).orEmpty().filterNotNull().map {
        val cls = it.javaClass
        PairedDevice(it, cls.getMethod("getName").invoke(it).toString(),
            cls.getMethod("getAddress").invoke(it).toString(),
            (cls.getMethod("getHandler").invoke(it) as Number).toInt())
    }

    companion object {
        const val HFP = 1
        const val A2DP = 2
        const val AUDIO_MASK = HFP or A2DP
    }
}
