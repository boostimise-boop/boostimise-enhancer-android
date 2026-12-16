package com.boostimise.enhancer.core

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The phone's model runner: ONNX Runtime (processor only) behind the three calls of the engine's bridge
 * protocol, which the Python engine makes through Chaquopy (app/src/main/python/bx_backend.py documents it):
 *
 *   create(request)  {"model": path, "threads": n, "inits": {"file": path, "index": [...]}|null}
 *   run(request)     {"id": n, "feeds": [{"name", "dtype", "shape", "file"}], "out_dir": path, "tag": text}
 *   close(id)
 *
 * Requests and answers are JSON texts; the tensors themselves are raw little-endian files (C order), mapped
 * into memory on the way in and written out on the way out, so nothing big passes through the Java heap.
 * Nothing in here is Android-specific: tools/ort_check.py + Cli.kt replay recorded sessions of the PC engine
 * through it with the desktop build of the same ONNX Runtime version.
 */
class OrtBridge {
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = ConcurrentHashMap<Int, Holder>()
    private val nextId = AtomicInteger(1)

    private class Holder(
        val session: OrtSession,
        val options: OrtSession.SessionOptions,
        val keep: List<AutoCloseable>,
        val outputNames: List<String>,
    ) {
        fun close() {
            runCatching { session.close() }
            runCatching { options.close() }
            for (k in keep) runCatching { k.close() }
        }
    }

    fun create(request: String): String {
        return try {
            val t0 = System.nanoTime()
            val req = JSONObject(request)
            val keep = ArrayList<AutoCloseable>()
            val options = OrtSession.SessionOptions()
            try {
                options.setIntraOpNumThreads(maxOf(1, req.optInt("threads", 4)))
                options.setInterOpNumThreads(1)
                options.setCPUArenaAllocator(false)             // memory goes back to the system after each call
                options.setMemoryPatternOptimization(false)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")   // idle threads sleep (battery)
                val inits = req.objOrNull("inits")
                if (inits != null) {
                    val blob = File(inits.getString("file")).readBytes()           // a few MB: the weights of a blend
                    for (e in inits.getJSONArray("index").objects()) {
                        val off = e.getInt("offset")
                        val n = e.getInt("nbytes")
                        val own = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder())   // aligned copy
                        own.put(blob, off, n)
                        own.flip()
                        val t = tensorOf(own, e.getString("dtype"), e.getJSONArray("shape").longs())
                        options.addInitializer(e.getString("name"), t)
                        keep += t
                    }
                }
                val session = env.createSession(req.getString("model"), options)
                val id = nextId.getAndIncrement()
                val outputs = session.outputInfo
                sessions[id] = Holder(session, options, keep, outputs.keys.toList())
                JSONObject()
                    .put("ok", true).put("id", id).put("ms", (System.nanoTime() - t0) / 1_000_000)
                    .put("inputs", describe(session.inputInfo))
                    .put("outputs", describe(outputs))
                    .toString()
            } catch (t: Throwable) {
                runCatching { options.close() }
                for (k in keep) runCatching { k.close() }
                throw t
            }
        } catch (t: Throwable) {
            failure(t)
        }
    }

    fun run(request: String): String {
        val tensors = ArrayList<OnnxTensor>()
        return try {
            val t0 = System.nanoTime()
            val req = JSONObject(request)
            val holder = sessions[req.getInt("id")] ?: error("the model was unloaded")
            val feeds = LinkedHashMap<String, OnnxTensor>()
            for (f in req.getJSONArray("feeds").objects()) {
                val t = readTensor(f)
                tensors += t
                feeds[f.getString("name")] = t
            }
            val outDir = File(req.getString("out_dir"))
            val tag = req.getString("tag")
            holder.session.run(feeds).use { result ->
                val outs = JSONArray()
                for (i in 0 until result.size()) {
                    val tensor = result.get(i) as OnnxTensor
                    val file = File(outDir, "out-$tag-$i.bin")
                    writeTensor(tensor, file)
                    outs.put(
                        JSONObject().put("name", holder.outputNames.getOrElse(i) { "output$i" })
                            .put("dtype", dtypeName(tensor.info.type)).put("shape", JSONArray(tensor.info.shape.toList()))
                            .put("file", file.path),
                    )
                }
                JSONObject().put("ok", true).put("outputs", outs).put("ms", (System.nanoTime() - t0) / 1_000_000).toString()
            }
        } catch (t: Throwable) {
            failure(t).let { JSONObject(it).put("outputs", JSONArray()).toString() }
        } finally {
            for (t in tensors) runCatching { t.close() }
        }
    }

    fun close(id: Int) {
        sessions.remove(id)?.close()
    }

    fun closeAll() {
        for (id in sessions.keys.toList()) close(id)
    }

    // ------------------------------------------------------------------------------------------ tensors
    private fun readTensor(f: JSONObject): OnnxTensor {
        val file = File(f.getString("file"))
        val shape = f.getJSONArray("shape").longs()
        val len = file.length()
        val buf: ByteBuffer = RandomAccessFile(file, "r").use { raf ->
            // mapped, not copied: the pages are the file's own (and cheap for the system to drop again)
            raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, len)
        }
        buf.order(ByteOrder.nativeOrder())
        return tensorOf(buf, f.getString("dtype"), shape)
    }

    private fun tensorOf(buf: ByteBuffer, dtype: String, shape: LongArray): OnnxTensor {
        buf.order(ByteOrder.nativeOrder())
        val expect = shape.fold(1L) { a, b -> a * b } * itemSize(dtype)
        require(buf.remaining().toLong() == expect) {
            "a $dtype tensor of shape ${shape.toList()} needs $expect bytes, the file has ${buf.remaining()}"
        }
        return when (dtype) {
            "float32" -> OnnxTensor.createTensor(env, buf.asFloatBuffer(), shape)
            "float64" -> OnnxTensor.createTensor(env, buf.asDoubleBuffer(), shape)
            "int64" -> OnnxTensor.createTensor(env, buf.asLongBuffer(), shape)
            "int32" -> OnnxTensor.createTensor(env, buf.asIntBuffer(), shape)
            "float16" -> OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.FLOAT16)
            "int8" -> OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.INT8)
            "uint8" -> OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.UINT8)
            "bool" -> OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.BOOL)
            else -> throw IllegalArgumentException("unsupported tensor type $dtype")
        }
    }

    private fun writeTensor(t: OnnxTensor, file: File) {
        val bytes = t.byteBuffer.order(ByteOrder.nativeOrder())         // a copy of the raw bytes, in native order
        FileOutputStream(file).channel.use { ch -> while (bytes.hasRemaining()) ch.write(bytes) }
    }

    private fun itemSize(dtype: String): Int = when (dtype) {
        "float64", "int64" -> 8
        "float32", "int32" -> 4
        "float16" -> 2
        "int8", "uint8", "bool" -> 1
        else -> throw IllegalArgumentException("unsupported tensor type $dtype")
    }

    private fun dtypeName(t: OnnxJavaType): String = when (t) {
        OnnxJavaType.FLOAT -> "float32"
        OnnxJavaType.FLOAT16 -> "float16"
        OnnxJavaType.DOUBLE -> "float64"
        OnnxJavaType.INT64 -> "int64"
        OnnxJavaType.INT32 -> "int32"
        OnnxJavaType.INT8 -> "int8"
        OnnxJavaType.UINT8 -> "uint8"
        OnnxJavaType.BOOL -> "bool"
        else -> throw IllegalArgumentException("unsupported tensor type $t")
    }

    private fun ortTypeName(t: OnnxJavaType): String = when (t) {
        OnnxJavaType.FLOAT -> "tensor(float)"
        OnnxJavaType.FLOAT16 -> "tensor(float16)"
        OnnxJavaType.DOUBLE -> "tensor(double)"
        OnnxJavaType.INT64 -> "tensor(int64)"
        OnnxJavaType.INT32 -> "tensor(int32)"
        OnnxJavaType.INT8 -> "tensor(int8)"
        OnnxJavaType.UINT8 -> "tensor(uint8)"
        OnnxJavaType.BOOL -> "tensor(bool)"
        else -> "tensor($t)"
    }

    private fun describe(info: Map<String, ai.onnxruntime.NodeInfo>): JSONArray {
        val arr = JSONArray()
        for ((name, node) in info) {
            val ti = node.info as? ai.onnxruntime.TensorInfo
            arr.put(
                JSONObject().put("name", name).put("shape", JSONArray(ti?.shape?.toList() ?: emptyList<Long>()))
                    .put("type", if (ti != null) ortTypeName(ti.type) else "unknown"),
            )
        }
        return arr
    }

    private fun failure(t: Throwable): String {
        val msg = t.message?.takeIf { it.isNotBlank() }?.let { "${t.javaClass.simpleName}: $it" } ?: t.javaClass.simpleName
        return JSONObject().put("ok", false).put("error", msg).toString()
    }
}
