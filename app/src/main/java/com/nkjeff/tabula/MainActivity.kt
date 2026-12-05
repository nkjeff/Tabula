package com.nkjeff.tabula

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors

private const val REQUEST_BLUETOOTH_CONNECT = 701
private val SYNC_UUID: UUID = UUID.fromString("5c6b7a80-0e4d-4a1d-9d3f-21c5d74f8201")

data class Note(
    val id: String,
    val title: String,
    val content: String,
    val updatedAt: Long,
    val deleted: Boolean = false
)

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var store: NoteStore
    private lateinit var statusText: TextView
    private lateinit var titleInput: EditText
    private lateinit var contentInput: EditText
    private lateinit var notesPanel: LinearLayout
    private var editingId: String? = null

    @Volatile
    private var serverSocket: BluetoothServerSocket? = null

    private val bluetoothAdapter: BluetoothAdapter?
        get() = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        window.decorView.systemUiVisibility = 0

        store = NoteStore(this)
        buildInterface()
        refreshNotes()
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(18), dp(20), dp(18), dp(16))
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(
                dp(18),
                insets.systemWindowInsetTop + dp(14),
                dp(18),
                insets.systemWindowInsetBottom + dp(14)
            )
            insets.consumeSystemWindowInsets()
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.BLACK)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(22))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        content.addView(label("墨记", 30f, true))
        content.addView(label("离线笔记 · 蓝牙双向同步", 13f, false).apply {
            setTextColor(Color.LTGRAY)
        }, marginParams(top = 3, bottom = 16))

        statusText = label("笔记仅保存在本机", 13f, false).apply {
            setTextColor(Color.LTGRAY)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.rgb(20, 20, 20), 10)
        }
        content.addView(statusText, marginParams(bottom = 12))

        val bluetoothButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        bluetoothButtons.addView(actionButton("等待连接") { startServer() }, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(6)
        })
        bluetoothButtons.addView(actionButton("连接设备") { chooseDevice() }, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(6)
        })
        content.addView(bluetoothButtons)
        content.addView(label("先在系统蓝牙设置中配对两台手机，再进行同步。", 12f, false).apply {
            setTextColor(Color.GRAY)
        }, marginParams(top = 8, bottom = 20))

        content.addView(label("编辑笔记", 18f, true), marginParams(bottom = 10))
        titleInput = editField("标题", false).apply {
            singleLine = true
        }
        content.addView(titleInput, marginParams(bottom = 9))

        contentInput = editField("写下你的内容……", true).apply {
            minHeight = dp(132)
            gravity = Gravity.TOP or Gravity.START
        }
        content.addView(contentInput, marginParams(bottom = 10))

        val saveRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        saveRow.addView(actionButton("保存笔记") { saveNote() }, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(6)
        })
        saveRow.addView(actionButton("清空编辑") { clearEditor() }, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(6)
        })
        content.addView(saveRow)
        content.addView(label("我的笔记", 18f, true), marginParams(top = 24, bottom = 10))
        notesPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(notesPanel)

        setContentView(root)
    }

    private fun label(value: String, size: Float, bold: Boolean): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.WHITE)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    }

    private fun editField(hintText: String, multiline: Boolean): EditText {
        return EditText(this).apply {
            hint = hintText
            textSize = 16f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(dp(13), dp(12), dp(13), dp(12))
            background = rounded(Color.rgb(20, 20, 20), 10)
            inputType = if (multiline) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
        }
    }

    private fun actionButton(value: String, action: () -> Unit): Button {
        return Button(this).apply {
            text = value
            textSize = 14f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(34, 34, 34), 10)
            setOnClickListener { action() }
        }
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1), Color.rgb(65, 65, 65))
        }
    }

    private fun marginParams(top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun setStatus(message: String) {
        mainHandler.post {
            if (::statusText.isInitialized) statusText.text = message
        }
    }

    private fun toast(message: String) {
        mainHandler.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun saveNote() {
        val title = titleInput.text.toString().trim()
        val body = contentInput.text.toString().trim()
        if (title.isEmpty() && body.isEmpty()) {
            toast("先写一点内容再保存")
            return
        }

        val current = store.load()
        val old = current.firstOrNull { it.id == editingId && !it.deleted }
        val note = Note(
            id = old?.id ?: UUID.randomUUID().toString(),
            title = title.ifEmpty { "无标题" },
            content = body,
            updatedAt = System.currentTimeMillis()
        )
        val updated = current.filterNot { it.id == note.id } + note
        store.save(updated)
        clearEditor()
        refreshNotes()
        setStatus("已保存到本机")
    }

    private fun clearEditor() {
        editingId = null
        titleInput.setText("")
        contentInput.setText("")
    }

    private fun refreshNotes() {
        if (!::notesPanel.isInitialized) return
        notesPanel.removeAllViews()
        val notes = store.load()
            .filterNot { it.deleted }
            .sortedByDescending { it.updatedAt }

        if (notes.isEmpty()) {
            notesPanel.addView(label("还没有笔记。写下第一条吧。", 13f, false).apply {
                setTextColor(Color.GRAY)
                setPadding(dp(4), dp(14), dp(4), dp(14))
            })
            return
        }

        notes.forEach { note ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(Color.rgb(15, 15, 15), 10)
                setOnClickListener {
                    editingId = note.id
                    titleInput.setText(note.title)
                    contentInput.setText(note.content)
                    setStatus("正在编辑笔记")
                }
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("删除这条笔记？")
                        .setMessage("删除记录会保留同步标记，并在另一台手机同步删除。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除") { _, _ -> deleteNote(note) }
                        .show()
                    true
                }
            }
            card.addView(label(note.title.ifEmpty { "无标题" }, 16f, true))
            val preview = note.content.replace("\\n", " ").take(110)
            card.addView(label(preview.ifEmpty { "（无正文）" }, 13f, false).apply {
                setTextColor(Color.LTGRAY)
            }, marginParams(top = 5))
            val time = android.text.format.DateFormat.format("yyyy-MM-dd HH:mm", Date(note.updatedAt))
            card.addView(label("修改于 $time · 长按删除", 11f, false).apply {
                setTextColor(Color.GRAY)
            }, marginParams(top = 8))
            notesPanel.addView(card, marginParams(bottom = 9))
        }
    }

    private fun deleteNote(note: Note) {
        val current = store.load().map {
            if (it.id == note.id) it.copy(updatedAt = System.currentTimeMillis(), deleted = true) else it
        }
        store.save(current)
        if (editingId == note.id) clearEditor()
        refreshNotes()
        setStatus("已删除；删除标记会随下次蓝牙同步传递")
    }

    private fun hasBluetoothPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_BLUETOOTH_CONNECT)
            return false
        }
        return true
    }

    private fun getReadyAdapter(): BluetoothAdapter? {
        if (!hasBluetoothPermission()) return null
        val adapter = bluetoothAdapter
        if (adapter == null) {
            toast("这台设备不支持蓝牙")
            return null
        }
        if (!adapter.isEnabled) {
            toast("请先打开蓝牙")
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            return null
        }
        return adapter
    }

    private fun startServer() {
        val adapter = getReadyAdapter() ?: return
        if (serverSocket != null) {
            toast("已经在等待连接")
            return
        }

        setStatus("正在启动蓝牙接收……")
        worker.execute {
            var listening: BluetoothServerSocket? = null
            try {
                listening = adapter.listenUsingRfcommWithServiceRecord("MojiNotes", SYNC_UUID)
                serverSocket = listening
                setStatus("等待另一台手机连接……")
                val socket = listening.accept()
                setStatus("已连接，正在合并笔记……")
                serverSocket = null
                listening.close()
                syncAsServer(socket)
            } catch (error: Exception) {
                serverSocket = null
                setStatus("蓝牙等待已结束")
                if (!isFinishing) toast("等待连接失败：$error")
            } finally {
                try { listening?.close() } catch (_: Exception) { }
            }
        }
    }

    private fun chooseDevice() {
        val adapter = getReadyAdapter() ?: return
        try {
            val devices = adapter.bondedDevices?.toList()?.sortedBy { it.name ?: it.address } ?: emptyList()
            if (devices.isEmpty()) {
                AlertDialog.Builder(this)
                    .setTitle("没有已配对设备")
                    .setMessage("请先到系统设置 → 蓝牙，将另一台手机与本机配对，然后返回这里。")
                    .setPositiveButton("知道了", null)
                    .show()
                return
            }
            val names = devices.map { device ->
                val name = device.name ?: "蓝牙设备"
                "$name\\n${device.address}"
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("选择要同步的手机")
                .setItems(names) { _, which -> connectTo(adapter, devices[which]) }
                .setNegativeButton("取消", null)
                .show()
        } catch (error: SecurityException) {
            toast("没有蓝牙连接权限，请允许“附近设备”权限")
        }
    }

    private fun connectTo(adapter: BluetoothAdapter, device: BluetoothDevice) {
        setStatus("正在连接……")
        worker.execute {
            var socket: BluetoothSocket? = null
            try {
                socket = device.createRfcommSocketToServiceRecord(SYNC_UUID)
                socket.connect()
                setStatus("已连接，正在交换笔记……")
                syncAsClient(socket)
            } catch (error: Exception) {
                setStatus("蓝牙同步失败")
                toast("连接失败：请确认另一台手机正在“等待连接”。")
            } finally {
                try { socket?.close() } catch (_: Exception) { }
            }
        }
    }

    private fun syncAsServer(socket: BluetoothSocket) {
        socket.use { connected ->
            val reader = BufferedReader(InputStreamReader(connected.inputStream, Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(connected.outputStream, Charsets.UTF_8))
            val remoteJson = reader.readLine() ?: throw IllegalStateException("对方没有发送笔记")
            val merged = mergeNotes(store.load(), parseNotes(remoteJson))
            store.save(merged)
            writer.write(serializeNotes(merged))
            writer.newLine()
            writer.flush()
            finishSync(merged.size)
        }
    }

    private fun syncAsClient(socket: BluetoothSocket) {
        socket.use { connected ->
            val writer = BufferedWriter(OutputStreamWriter(connected.outputStream, Charsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(connected.inputStream, Charsets.UTF_8))
            writer.write(serializeNotes(store.load()))
            writer.newLine()
            writer.flush()
            val mergedJson = reader.readLine() ?: throw IllegalStateException("没有收到同步结果")
            val merged = mergeNotes(store.load(), parseNotes(mergedJson))
            store.save(merged)
            finishSync(merged.size)
        }
    }

    private fun finishSync(count: Int) {
        setStatus("同步完成 · 已合并 $count 条记录")
        mainHandler.post { refreshNotes() }
        toast("蓝牙同步完成")
    }

    override fun onDestroy() {
        try { serverSocket?.close() } catch (_: Exception) { }
        worker.shutdownNow()
        super.onDestroy()
    }
}

class NoteStore(context: android.content.Context) {
    private val file = java.io.File(context.filesDir, "notes.json")

    @Synchronized
    fun load(): List<Note> {
        if (!file.exists()) return emptyList()
        return try {
            parseNotes(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun save(notes: List<Note>) {
        val temp = java.io.File(file.parentFile, "notes.tmp")
        temp.writeText(serializeNotes(notes), Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!temp.renameTo(file)) {
            file.writeText(serializeNotes(notes), Charsets.UTF_8)
            temp.delete()
        }
    }
}

private fun serializeNotes(notes: List<Note>): String {
    val array = JSONArray()
    notes.forEach { note ->
        array.put(
            JSONObject()
                .put("id", note.id)
                .put("title", note.title)
                .put("content", note.content)
                .put("updatedAt", note.updatedAt)
                .put("deleted", note.deleted)
        )
    }
    return array.toString()
}

private fun parseNotes(json: String): List<Note> {
    val array = JSONArray(json)
    val result = ArrayList<Note>(array.length())
    for (index in 0 until array.length()) {
        val item = array.getJSONObject(index)
        result.add(
            Note(
                id = item.getString("id"),
                title = item.optString("title"),
                content = item.optString("content"),
                updatedAt = item.optLong("updatedAt"),
                deleted = item.optBoolean("deleted", false)
            )
        )
    }
    return result
}

private fun mergeNotes(local: List<Note>, remote: List<Note>): List<Note> {
    val merged = LinkedHashMap<String, Note>()
    (local + remote).forEach { candidate ->
        val old = merged[candidate.id]
        if (old == null || noteRank(candidate) > noteRank(old)) {
            merged[candidate.id] = candidate
        }
    }
    return merged.values.sortedByDescending { it.updatedAt }
}

private fun noteRank(note: Note): String {
    val time = note.updatedAt.toString().padStart(20, '0')
    val deleted = if (note.deleted) "1" else "0"
    return "$time|$deleted|${note.title}|${note.content}"
}
