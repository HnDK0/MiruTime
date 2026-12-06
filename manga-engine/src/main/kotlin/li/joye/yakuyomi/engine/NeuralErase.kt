package li.joye.yakuyomi.engine

/**
 * Neural half of text removal: reconstructs the page background under the erase mask.
 *
 * [run] receives the page as planar RGB in [-1, 1] with holes already zeroed, a [size]x[size] mask
 * (1 = erase) and must fill [out] with the reconstructed planar RGB in [-1, 1]. Returns 0 on
 * success. The pipeline builds those arrays once, so every backend sees identical input.
 */
interface NeuralErase : AutoCloseable {

    /** Backend label for logs / on-screen A-B. */
    val name: String

    fun run(img: FloatArray, mask: FloatArray, size: Int, out: FloatArray): Int
}
