package io.alyp.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

data class AlypDetection(
    val label: String,
    val score: Float,
    val x: Float,
    val y: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

data class AlypFrameAnalysis(
    val detections: List<AlypDetection>,
    val terrain: IntArray,
    val terrainWidth: Int,
    val terrainHeight: Int
)

class VisionEngine(context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val entityLabels = loadLabels(context, "entities")
    private val objectiveLabels = loadLabels(context, "objectives")
    private val entities = openModel(context, "entities.onnx")
    private val objectives = openModel(context, "objectives.onnx")
    private val terrain = openModel(context, "terrain.onnx")

    @Synchronized
    fun analyze(frame: Bitmap, threshold: Float = DEFAULT_CONFIDENCE): AlypFrameAnalysis {
        require(threshold > 0f && threshold < 1f) { "Confidence threshold must be between 0 and 1." }
        val poseInput = preprocess(frame, POSE_WIDTH, POSE_HEIGHT)
        val detectedEntities = infer(
            entities,
            poseInput.tensor,
            entityLabels,
            poseInput.transform,
            POSE_WIDTH,
            POSE_HEIGHT,
            threshold
        )
        val detectedObjectives = infer(
            objectives,
            poseInput.tensor,
            objectiveLabels,
            poseInput.transform,
            POSE_WIDTH,
            POSE_HEIGHT,
            threshold
        )
        val terrainInput = preprocess(frame, TERRAIN_WIDTH, TERRAIN_HEIGHT)
        val terrainMask = inferTerrain(terrainInput)
        return AlypFrameAnalysis(
            (detectedEntities + detectedObjectives).sortedByDescending { it.score },
            terrainMask,
            terrainInput.transform.width,
            terrainInput.transform.height
        )
    }

    override fun close() {
        entities.close()
        objectives.close()
        terrain.close()
    }

    private fun infer(
        session: OrtSession,
        data: FloatArray,
        labels: List<String>,
        transform: LetterboxTransform,
        inputWidth: Int,
        inputHeight: Int,
        threshold: Float
    ): List<AlypDetection> {
        val buffer = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(data)
            .apply { rewind() }
        val tensor = OnnxTensor.createTensor(
            environment,
            buffer,
            longArrayOf(1, 3, inputHeight.toLong(), inputWidth.toLong())
        )
        tensor.use {
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val output = (result[0] as OnnxTensor).value as Array<Array<FloatArray>>
                return decode(output[0], labels, transform, threshold)
            }
        }
    }

    private fun inferTerrain(input: PreparedInput): IntArray {
        val buffer = ByteBuffer.allocateDirect(input.tensor.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(input.tensor)
            .apply { rewind() }
        val tensor = OnnxTensor.createTensor(
            environment,
            buffer,
            longArrayOf(1, 3, TERRAIN_HEIGHT.toLong(), TERRAIN_WIDTH.toLong())
        )
        tensor.use {
            val outputs = terrain.run(mapOf(terrain.inputNames.first() to tensor))
            outputs.use { result ->
                val classTensor = result.get("class_ids").get() as OnnxTensor
                val confidenceTensor = result.get("confidence").get() as OnnxTensor
                val classes = classTensor.byteBuffer.apply { rewind() }
                val confidence = confidenceTensor.floatBuffer.apply { rewind() }
                val expectedPixels = TERRAIN_WIDTH * TERRAIN_HEIGHT
                require(classes.remaining() >= expectedPixels &&
                    confidence.remaining() >= expectedPixels
                ) { "Unexpected terrain model output shape." }
                val classIds = ByteArray(expectedPixels)
                val scores = FloatArray(expectedPixels)
                classes.get(classIds)
                confidence.get(scores)
                val view = input.transform
                return IntArray(view.width * view.height) { index ->
                    val x = index % view.width + view.left
                    val y = index / view.width + view.top
                    val sourceIndex = y * TERRAIN_WIDTH + x
                    if (scores[sourceIndex] >= TERRAIN_CONFIDENCE) {
                        classIds[sourceIndex].toInt() and 0xff
                    } else {
                        UNKNOWN_TERRAIN
                    }
                }
            }
        }
    }

    private fun openModel(context: Context, filename: String): OrtSession {
        val model = context.assets.open(filename).use { it.readBytes() }
        val options = OrtSession.SessionOptions()
        return try {
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            environment.createSession(model, options)
        } finally {
            options.close()
        }
    }

    private fun decode(
        output: Array<FloatArray>,
        labels: List<String>,
        transform: LetterboxTransform,
        threshold: Float
    ): List<AlypDetection> {
        val anchors = output.firstOrNull()?.size ?: return emptyList()
        val fields = 4 + labels.size + 3
        require(output.size == fields && output.all { it.size == anchors }) {
            "Unexpected pose model output shape."
        }
        val byClass = Array(labels.size) { mutableListOf<Candidate>() }
        for (anchor in 0 until anchors) {
            var bestClass = 0
            var confidence = output[4][anchor]
            for (classIndex in 1 until labels.size) {
                val score = output[4 + classIndex][anchor]
                if (score > confidence) {
                    bestClass = classIndex
                    confidence = score
                }
            }
            if (confidence < threshold || !confidence.isFinite()) continue
            if (output.any { !it[anchor].isFinite() }) continue
            val width = output[2][anchor]
            val height = output[3][anchor]
            byClass[bestClass] += Candidate(
                anchor,
                confidence,
                output[0][anchor] - width * 0.5f,
                output[1][anchor] - height * 0.5f,
                width,
                height
            )
        }

        val detections = mutableListOf<AlypDetection>()
        byClass.forEachIndexed { classIndex, candidates ->
            val kept = mutableListOf<Candidate>()
            candidates.sortedWith(
                compareByDescending<Candidate> { it.score }.thenBy { it.anchor }
            ).forEach { candidate ->
                if (kept.none { overlaps(candidate, it) }) {
                    kept += candidate
                    val keypoint = fields - 3
                    val pointX: Float
                    val pointY: Float
                    if (output[keypoint + 2][candidate.anchor] >= KEYPOINT_CONFIDENCE) {
                        pointX = mapX(output[keypoint][candidate.anchor], transform)
                        pointY = mapY(output[keypoint + 1][candidate.anchor], transform)
                    } else {
                        pointX = mapX(candidate.x + candidate.width * 0.5f, transform)
                        pointY = mapY(candidate.y + candidate.height, transform)
                    }
                    detections += AlypDetection(
                        labels[classIndex],
                        candidate.score,
                        pointX,
                        pointY,
                        mapX(candidate.x, transform),
                        mapY(candidate.y, transform),
                        mapX(candidate.x + candidate.width, transform),
                        mapY(candidate.y + candidate.height, transform)
                    )
                }
            }
        }
        return detections
    }

    private fun preprocess(frame: Bitmap, width: Int, height: Int): PreparedInput {
        val scale = min(width.toFloat() / frame.width, height.toFloat() / frame.height)
        val scaledWidth = max(1, round(frame.width * scale).toInt())
        val scaledHeight = max(1, round(frame.height * scale).toInt())
        val left = (width - scaledWidth) / 2
        val top = (height - scaledHeight) / 2
        val canvasBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        canvas.drawColor(Color.rgb(PADDING_COLOR, PADDING_COLOR, PADDING_COLOR))
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            frame,
            null,
            Rect(left, top, left + scaledWidth, top + scaledHeight),
            paint
        )

        val pixels = IntArray(width * height)
        canvasBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        canvasBitmap.recycle()
        val planeSize = width * height
        val tensor = FloatArray(planeSize * 3)
        for (index in pixels.indices) {
            val pixel = pixels[index]
            tensor[index] = Color.red(pixel) / 255f
            tensor[planeSize + index] = Color.green(pixel) / 255f
            tensor[planeSize * 2 + index] = Color.blue(pixel) / 255f
        }
        return PreparedInput(
            tensor,
            LetterboxTransform(left, top, scaledWidth, scaledHeight)
        )
    }

    private fun loadLabels(context: Context, filename: String): List<String> {
        val model = JSONObject(context.assets.open("$filename.json").bufferedReader().use { it.readText() })
        val classes = model.getJSONObject("classes")
        return (0 until classes.length()).map { classes.getString(it.toString()) }
    }

    private fun overlaps(a: Candidate, b: Candidate): Boolean {
        val area = a.width.toDouble() * a.height + b.width.toDouble() * b.height
        if (area <= Double.MIN_VALUE) return true
        val intersectionWidth = min(a.x + a.width, b.x + b.width) - max(a.x, b.x)
        val intersectionHeight = min(a.y + a.height, b.y + b.height) - max(a.y, b.y)
        if (intersectionWidth <= 0f || intersectionHeight <= 0f) return false
        val intersection = intersectionWidth.toDouble() * intersectionHeight
        val union = area - intersection
        return union <= 0.0 || intersection / union > NMS_IOU_THRESHOLD
    }

    private fun mapX(value: Float, transform: LetterboxTransform): Float =
        ((value - transform.left) / transform.width).coerceIn(0f, 1f)

    private fun mapY(value: Float, transform: LetterboxTransform): Float =
        ((value - transform.top) / transform.height).coerceIn(0f, 1f)

    private data class Candidate(
        val anchor: Int,
        val score: Float,
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float
    )

    private data class LetterboxTransform(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int
    )

    private data class PreparedInput(
        val tensor: FloatArray,
        val transform: LetterboxTransform
    )

    companion object {
        private const val POSE_WIDTH = 640
        private const val POSE_HEIGHT = 384
        private const val TERRAIN_WIDTH = 832
        private const val TERRAIN_HEIGHT = 480
        private const val PADDING_COLOR = 114
        private const val TERRAIN_CONFIDENCE = 0.55f
        private const val UNKNOWN_TERRAIN = 255
        private const val KEYPOINT_CONFIDENCE = 0.4f
        private const val NMS_IOU_THRESHOLD = 0.55
        private const val DEFAULT_CONFIDENCE = 0.7f
    }
}
