package id.narutama.devkit

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One disposable guest. A child process owns the VM and its network connections. */
internal class NativePreview(
    private val activity: Activity,
    private val executable: File,
    private val apk: File,
    openWeb: () -> Unit
) : AutoCloseable {
    private val screen = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.BLACK)
    }
    private val status = TextView(activity).apply {
        setTextColor(Color.WHITE)
        text = "Starting EmuDroid Lite…"
        gravity = Gravity.CENTER
    }
    private val workers = Executors.newFixedThreadPool(2)
    private val input = ArrayBlockingQueue<IntArray>(128)
    private val closed = AtomicBoolean()
    @Volatile private var process: Process? = null

    init {
        val keyboard = EditText(activity).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine()
            setText(" ")
            setSelection(1)
            alpha = 0f
            setOnEditorActionListener { _, _, _ -> key(KeyEvent.KEYCODE_ENTER); true }
            addTextChangedListener(object : android.text.TextWatcher {
                private var resetting = false
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable) {
                    if (resetting || android.view.inputmethod.BaseInputConnection.getComposingSpanStart(s) >= 0) return
                    if (s.isEmpty()) key(KeyEvent.KEYCODE_DEL)
                    s.toString().removePrefix(" ").codePoints().forEach { input.offer(intArrayOf(5, it, 0)) }
                    resetting = true
                    s.replace(0, s.length, " ")
                    setSelection(1)
                    resetting = false
                }
            })
        }
        val controls = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Button(activity).apply {
                text = "Back"
                setOnClickListener { key(KeyEvent.KEYCODE_BACK) }
            })
            addView(keyboard, LinearLayout.LayoutParams(1, 1))
            addView(Button(activity).apply {
                text = "Keyboard"
                setOnClickListener {
                    keyboard.requestFocus()
                    activity.getSystemService(InputMethodManager::class.java).showSoftInput(keyboard, 0)
                }
            })
            addView(status, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(activity).apply {
                text = "Web"
                setOnClickListener { openWeb() }
            })
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(16, 20, 27))
            addView(screen, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            addView(controls)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        activity.setContentView(layout)
        screen.setOnTouchListener { view, event ->
            val image = screen.drawable ?: return@setOnTouchListener false
            val inverse = Matrix()
            if (!screen.imageMatrix.invert(inverse)) return@setOnTouchListener false
            val point = floatArrayOf(event.x, event.y)
            inverse.mapPoints(point)
            if (event.actionMasked == MotionEvent.ACTION_DOWN && !image.bounds.contains(point[0].toInt(), point[1].toInt())) {
                return@setOnTouchListener false
            }
            if (event.actionMasked in 0..3) {
                input.offer(intArrayOf(event.actionMasked, point[0].toInt(), point[1].toInt()))
            }
            if (event.actionMasked == MotionEvent.ACTION_UP) view.performClick()
            true
        }
        workers.execute { launch() }
    }

    private fun key(code: Int) {
        input.offer(intArrayOf(4, KeyEvent.ACTION_DOWN, code))
        input.offer(intArrayOf(4, KeyEvent.ACTION_UP, code))
    }

    private fun launch() {
        val directory = File(activity.cacheDir, "emudroid-" + java.util.UUID.randomUUID())
        try {
            check(directory.mkdirs() || directory.isDirectory)
            val packs = listOf("system.pack", "extra.pack").map { name ->
                val file = File(directory, name)
                activity.assets.open("emudroidlite/$name").use { source ->
                    file.outputStream().use { source.copyTo(it) }
                }
                file.absolutePath
            }
            if (closed.get()) return
            val child = ProcessBuilder(listOf(executable.absolutePath) + packs + apk.absolutePath)
                .directory(directory)
                .redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
                .start()
            process = child
            if (closed.get()) return
            workers.execute { writeInput(child) }
            DataInputStream(child.inputStream.buffered(65536)).use { stream -> readFrames(stream) }
            if (child.waitFor() == 0) {
                activity.runOnUiThread { if (!closed.get()) activity.finish() }
                return
            }
            error("Native session stopped")
        } catch (error: Exception) {
            activity.runOnUiThread {
                if (!closed.get()) status.text = "Native preview failed. Try Web."
            }
        } finally {
            closeProcess()
            directory.deleteRecursively()
        }
    }

    private fun writeInput(child: Process) {
        try {
            val stream = DataOutputStream(child.outputStream.buffered())
            while (!closed.get()) {
                val event = input.take()
                for (word in event) stream.writeInt(word)
                stream.flush()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: IOException) {
            child.destroyForcibly()
        }
    }

    private fun readFrames(stream: DataInputStream) {
        var bitmap: Bitmap? = null
        var colors = ByteArray(0)
        while (!closed.get()) {
            val width = stream.readInt()
            val height = stream.readInt()
            val left = stream.readInt()
            val top = stream.readInt()
            val w = stream.readInt()
            val h = stream.readInt()
            val more = stream.readInt()
            require(width in 1..4096 && height in 1..4096 && width * height <= 4096 * 1024)
            require(w in 1..width && h in 1..height && left in 0..width - w && top in 0..height - h)
            if (bitmap == null || bitmap.width != width || bitmap.height != height) {
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                colors = ByteArray(width * height * 4)
            }
            for (y in top until top + h) {
                stream.readFully(colors, (y * width + left) * 4, w * 4)
            }
            if (more == 0) {
                val frame = bitmap
                val rendered = CountDownLatch(1)
                activity.runOnUiThread {
                    try {
                        if (!closed.get()) {
                            frame.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(colors))
                            screen.setImageBitmap(frame)
                            status.text = "Native · Online"
                        }
                    } finally {
                        rendered.countDown()
                    }
                }
                rendered.await()
            }
        }
    }

    private fun closeProcess() {
        process?.destroyForcibly()
        workers.shutdownNow()
    }

    override fun close() {
        closed.set(true)
        closeProcess()
    }
}
