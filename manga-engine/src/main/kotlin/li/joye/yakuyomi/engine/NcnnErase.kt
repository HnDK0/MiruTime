package li.joye.yakuyomi.engine

/**
 * AOT-GAN text removal on NCNN (arm64 only). Kept as the A/B reference while the ONNX backend
 * [dev.mirutime.manga.OnnxAotErase] replaces it for the 4-ABI build.
 */
class NcnnErase(modelPath: String) : NeuralErase {

    override val name: String = "NCNN-CPU"

    private var handle: Long = 0L

    init {
        check(modelPath.endsWith(".param")) { "text removal needs an NCNN `.param` model (AOT-GAN): $modelPath" }
        check(NcnnBackend.available) { "NCNN native library is not loaded, cannot erase text" }
        val bin = modelPath.removeSuffix(".param") + ".bin"
        // Keep the fast Winograd/SGEMM path: the memory-first loader made a page take ~80 s on
        // a 2 GB device. Peak is bounded by [InpainterConfig.tileSize] instead (low-RAM uses 640).
        handle = NcnnBackend.createNet(modelPath, bin, NcnnFlavor.DEFAULT)
        check(handle != 0L) { "NCNN AOT model load failed: $modelPath" }
    }

    override fun run(img: FloatArray, mask: FloatArray, size: Int, out: FloatArray): Int =
        NcnnBackend.inpaintAot(handle, img, mask, size, out)

    override fun close() {
        if (handle != 0L) { NcnnBackend.releaseNet(handle); handle = 0L }
    }
}
