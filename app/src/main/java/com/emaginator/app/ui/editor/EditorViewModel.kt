package com.emaginator.app.ui.editor

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.emaginator.app.imaging.Adjustments
import com.emaginator.app.imaging.AutoEnhance
import com.emaginator.app.imaging.BitmapIO
import com.emaginator.app.imaging.Bokeh
import com.emaginator.app.imaging.PixelIO
import com.emaginator.app.imaging.Grade
import com.emaginator.app.imaging.LocalEdit
import com.emaginator.app.imaging.MaskShape
import com.emaginator.app.imaging.ColorLut
import com.emaginator.app.imaging.CubeLut
import com.emaginator.app.imaging.LutEntry
import com.emaginator.app.imaging.LutInput
import com.emaginator.app.imaging.LutLibrary
import com.emaginator.app.imaging.Geometry
import com.emaginator.app.imaging.GeometryOps
import com.emaginator.app.imaging.ImageEngine
import com.emaginator.app.imaging.Looks
import com.emaginator.app.imaging.NRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.sqrt

/** Everything that defines an edit. Immutable so undo/redo is just a stack of these. */
@Immutable
data class EditState(
    val lookId: String = Looks.Original.id,
    val lookAmount: Float = 1f,
    val autoTone: Adjustments? = null,
    val autoAmount: Float = 1f,
    val sharpen: Adjustments? = null,
    val manual: Adjustments = Adjustments.None,
    val geometry: Geometry = Geometry(),
    /** Background blur strength 0..1 (0 = off), like a portrait aperture. */
    val bokeh: Float = 0f,
    /** Locked crop shape (width / height of the image), null = free. Part of the state so undo restores it. */
    val cropRatio: Float? = null,
    /** Tone curves and per-colour (HSL) changes. */
    val grade: Grade = Grade.None,
    /** Masked edits (radial, graduated, subject / background), applied in order. */
    val locals: List<LocalEdit> = emptyList(),
) {
    /** A subject mask is needed for the background blur or for any subject / background edit. */
    val needsSubject get() = bokeh > 0.01f || locals.any { it.shape is MaskShape.Subject && !it.isIdentity }

    fun effective(): Adjustments {
        var a = Looks.byId(lookId).adjustments * lookAmount
        autoTone?.let { a += it * autoAmount }
        sharpen?.let { a += it }
        return a + manual
    }
}

enum class EditorTool { Auto, Looks, Adjust, Curve, Color, Local, Crop }

/** Copy an edit from one photo and paste it onto others (crop excluded, it belongs to its photo). */
object EditClipboard {
    var state by mutableStateOf<EditState?>(null)
}

class EditorViewModel(app: Application) : AndroidViewModel(app) {

    var loading by mutableStateOf(true); private set
    var failed by mutableStateOf(false); private set
    var state by mutableStateOf(EditState()); private set
    var tool by mutableStateOf(EditorTool.Auto)
        private set
    var rendered by mutableStateOf<ImageBitmap?>(null); private set
    var original by mutableStateOf<ImageBitmap?>(null); private set
    var rendering by mutableStateOf(false); private set
    var saving by mutableStateOf(false); private set
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    var analyzing by mutableStateOf(false); private set
    /** Set when the last save had to be smaller than the original (the phone gave the app too little memory). */
    var exportNote by mutableStateOf<String?>(null); private set
    var cropRatio: Float?
        get() = state.cropRatio
        set(v) { state = state.copy(cropRatio = v) }
    val lookThumbs = mutableStateMapOf<String, ImageBitmap>()

    private var loadedUri: Uri? = null
    private var previewSrc: Bitmap? = null
    /** A smaller copy rendered while a control is being dragged, so the picture follows your finger. */
    private var previewFast: Bitmap? = null
    private var orientedKey: Geometry? = null
    private var oriented: Bitmap? = null
    private var orientedFastKey: Geometry? = null
    private var orientedFast: Bitmap? = null
    private var lastRenderFast = false
    /** Brightness histogram of the current result (64 bins, shares of all pixels), for the curve panel. */
    var histogram by mutableStateOf<FloatArray?>(null); private set
    /** The local edit being worked on (its handles are shown on the picture). */
    var selectedLocal by mutableStateOf<Int?>(null)
    /** Subject / background edits are on but no subject could be found. */
    var subjectMissing by mutableStateOf(false); private set
    private var lastAnalysis: Pair<Geometry, AutoEnhance.Analysis>? = null

    private var committed = EditState()
    private var savedState: EditState? = null
    private var savedUri: Uri? = null
    private val undoStack = ArrayDeque<EditState>()
    private val redoStack = ArrayDeque<EditState>()

    /** Tiny copy of the result; upscaled it doubles as a soft ambient backdrop on every Android version. */
    var ambient by mutableStateOf<ImageBitmap?>(null); private set

    private data class RenderKey(
        val adj: Adjustments, val grade: Grade, val locals: List<LocalEdit>, val geometry: Geometry,
        val generation: Int, val bokeh: Float, val needsSubject: Boolean, val fast: Boolean,
    )
    private var maskFor: Pair<Geometry, com.emaginator.app.imaging.Bokeh.Mask?>? = null
    var blurStatus by mutableStateOf<String?>(null); private set
    private val requests = MutableStateFlow<RenderKey?>(null)

    private companion object {
        const val PREVIEW_EDGE = 2048
        const val FAST_EDGE = 1024
    }
    private var generation = 0
    private var loadJob: Job? = null

    val isDirty get() = state != (savedState ?: EditState()) && undoStack.isNotEmpty()

    init {
        viewModelScope.launch { renderLoop() }
    }

    private suspend fun renderLoop() {
        requests.filterNotNull().collectLatest { key ->
            val full = previewSrc ?: return@collectLatest
            val src = if (key.fast) previewFast ?: full else full
            rendering = true
            try {
                val (base, out, tiny) = withContext(Dispatchers.Default) {
                    val o = orientedFor(src, key.geometry, key.fast)
                    val b0 = GeometryOps.crop(o, key.geometry.crop)
                    val subject = if (key.needsSubject) subjectFor(b0, key.geometry) else null
                    subjectMissing = key.needsSubject && subject == null
                    val b = if (key.bokeh > 0.01f) withBlur(b0, subject, key.bokeh) else b0
                    val r = ImageEngine.process(b, key.adj, key.grade, key.locals, subject)
                    if (!key.fast) histogram = histogramOf(r)
                    val tw = 24
                    val th = (tw * r.height / r.width.toFloat()).toInt().coerceAtLeast(1)
                    // "Original" for hold-to-compare is the photo before any edit, background blur included.
                    Triple(b0, r, Bitmap.createScaledBitmap(r, tw, th, true))
                }
                lastRenderFast = key.fast
                original = base.asImageBitmap()
                rendered = out.asImageBitmap()
                ambient = tiny.asImageBitmap()
            } finally {
                rendering = false
            }
        }
    }

    /** Rotation/flip/straighten are cached since crop drags happen far more often. */
    @Synchronized
    private fun orientedFor(src: Bitmap, g: Geometry, fast: Boolean = false): Bitmap {
        val key = g.orientationOnly
        if (fast) {
            val cached = orientedFast
            if (cached != null && orientedFastKey == key) return cached
            return GeometryOps.orient(src, key).also { orientedFast = it; orientedFastKey = key }
        }
        val cached = oriented
        if (cached != null && orientedKey == key) return cached
        return GeometryOps.orient(src, key).also { oriented = it; orientedKey = key }
    }

    private fun requestRender(fast: Boolean = false) {
        val s = state
        val g = if (tool == EditorTool.Crop) s.geometry.copy(crop = NRect.Full) else s.geometry
        requests.value = RenderKey(s.effective(), s.grade, s.locals, g, generation, s.bokeh, s.needsSubject, fast)
    }

    /** 64-bin brightness histogram of [b], each bin a share of all pixels. */
    private fun histogramOf(b: Bitmap): FloatArray {
        val sw = 160
        val sh = (sw * b.height / b.width.toFloat()).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(b, sw, sh, false)
        val px = IntArray(sw * sh).also { small.getPixels(it, 0, sw, 0, 0, sw, sh) }
        if (small !== b) small.recycle()
        val bins = FloatArray(64)
        for (c in px) bins[((54 * ((c shr 16) and 0xFF) + 183 * ((c shr 8) and 0xFF) + 19 * (c and 0xFF)) shr 8) shr 2] += 1f
        for (i in bins.indices) bins[i] /= px.size.toFloat()
        return bins
    }

    fun load(uri: Uri) {
        if (loadedUri == uri && (previewSrc != null || loadJob?.isActive == true)) return
        loadedUri = uri
        generation++
        loading = true
        failed = false
        loadJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            // The editor works on a screen-sized copy; saving decodes the original again at full size.
            val prev = BitmapIO.decode(ctx, uri, PREVIEW_EDGE)
            if (prev == null) { failed = true; loading = false; return@launch }
            previewSrc = prev
            previewFast = withContext(Dispatchers.Default) {
                val k = FAST_EDGE.toFloat() / max(prev.width, prev.height)
                if (k >= 1f) prev
                else Bitmap.createScaledBitmap(prev, (prev.width * k).toInt().coerceAtLeast(1), (prev.height * k).toInt().coerceAtLeast(1), true)
            }
            orientedKey = null; oriented = null; orientedFastKey = null; orientedFast = null
            maskFor = null; selectedLocal = null; histogram = null
            state = EditState(); committed = state; savedState = null; savedUri = null
            undoStack.clear(); redoStack.clear(); refreshHistory()
            loading = false
            requestRender()
            buildLookThumbs(prev)
        }
    }

    private fun buildLookThumbs(src: Bitmap) {
        viewModelScope.launch {
            lookThumbs.clear()
            val small = withContext(Dispatchers.Default) {
                val s = 200f / max(src.width, src.height)
                Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(1), (src.height * s).toInt().coerceAtLeast(1), true)
            }
            thumbSrc = small
            for (look in Looks.all) {
                lookThumbs[look.id] = ImageEngine.process(small, look.adjustments).asImageBitmap()
            }
            refreshLuts()
        }
    }

    // ---------------------------------------------------------------- LUTs

    /** Built-in cinema looks plus every .cube you've imported. */
    var luts by mutableStateOf<List<LutEntry>>(emptyList()); private set
    val lutThumbs = mutableStateMapOf<String, ImageBitmap>()
    /** One-off message for the LUT panel (imported, exported, or why a file was refused). */
    var lutMessage by mutableStateOf<String?>(null)
    private var thumbSrc: Bitmap? = null

    fun refreshLuts() {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            luts = LutLibrary.list(ctx)
            val small = thumbSrc ?: return@launch
            for (e in luts) {
                if (lutThumbs.containsKey(e.id)) continue
                val a = LutLibrary.applied(ctx, e.id) ?: continue
                lutThumbs[e.id] = ImageEngine.process(small, Adjustments.None, Grade(lut = a)).asImageBitmap()
            }
        }
    }

    /** Applies a LUT from the library (null removes it), keeping the current strength. */
    fun selectLut(id: String?) {
        if (id == null) { edit { it.copy(grade = it.grade.copy(lut = null)) }; return }
        viewModelScope.launch {
            val amount = state.grade.lut?.amount ?: 1f
            val a = LutLibrary.applied(getApplication(), id, amount)
            if (a == null) { lutMessage = "Couldn't load this LUT"; return@launch }
            edit { it.copy(grade = it.grade.copy(lut = a)) }
        }
    }

    fun previewLutAmount(v: Float) = previewGrade { g -> g.copy(lut = g.lut?.copy(amount = v)) }

    /** The log format the LUT expects; remembered for that LUT. */
    fun setLutInput(input: LutInput) {
        val cur = state.grade.lut ?: return
        viewModelScope.launch {
            LutLibrary.setInput(getApplication(), cur.id, input)
            edit { it.copy(grade = it.grade.copy(lut = cur.copy(input = input))) }
            lutThumbs.remove(cur.id)
            refreshLuts()
        }
    }

    fun importLut(uri: Uri) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            runCatching { LutLibrary.importAny(ctx, uri) }
                .onSuccess { list ->
                    val e = list.first()
                    lutMessage = if (list.size == 1) "Imported \"${e.name}\" · input ${e.input.label}"
                    else "Imported ${list.size} LUTs from the pack"
                    refreshLuts()
                    selectLut(e.id)
                }
                .onFailure { lutMessage = it.message ?: "Couldn't read this file as a .cube LUT" }
        }
    }

    fun deleteLut(id: String) {
        viewModelScope.launch {
            LutLibrary.delete(getApplication(), id)
            if (state.grade.lut?.id == id) edit { it.copy(grade = it.grade.copy(lut = null)) }
            lutThumbs.remove(id)
            refreshLuts()
        }
    }

    /**
     * Writes the current colour and tone (look, adjustments, curves, HSL and LUT) as a 33-point .cube,
     * for use in other apps. Local edits, detail, vignette and grain aren't colour tables, so they're not in it.
     */
    fun exportLut(out: Uri) {
        viewModelScope.launch {
            val s = state
            runCatching {
                val cube = withContext(Dispatchers.Default) {
                    CubeLut.fromColorLut(ColorLut.build(s.effective().clamped(), s.grade), "Emaginator edit")
                }
                LutLibrary.export(getApplication(), cube, out)
            }.onSuccess { lutMessage = "Exported as .cube (colour and tone; not local edits, detail or grain)" }
                .onFailure { lutMessage = "Couldn't write the LUT: ${it.message}" }
        }
    }

    // ---------------------------------------------------------------- edits & history

    /** Live update while a control moves; call [commit] when the gesture ends. */
    fun preview(transform: (EditState) -> EditState) {
        state = transform(state)
        requestRender(fast = true)
    }

    fun commit() {
        // The gesture is over: replace the quick low-resolution render with the full preview.
        if (lastRenderFast || requests.value?.fast == true) requestRender()
        if (state == committed) return
        undoStack.addLast(committed)
        if (undoStack.size > 60) undoStack.removeFirst()
        redoStack.clear()
        committed = state
        refreshHistory()
    }

    fun edit(transform: (EditState) -> EditState) { preview(transform); commit() }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(committed)
        committed = prev; state = prev
        refreshHistory(); requestRender()
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(committed)
        committed = next; state = next
        refreshHistory(); requestRender()
    }

    private fun refreshHistory() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }

    fun selectTool(t: EditorTool) {
        tool = t
        requestRender()
    }

    // ---------------------------------------------------------------- smart tools

    private suspend fun analysis(): AutoEnhance.Analysis? {
        val src = previewSrc ?: return null
        val g = state.geometry
        lastAnalysis?.let { (key, a) -> if (key == g) return a }
        analyzing = true
        try {
            val a = withContext(Dispatchers.Default) {
                val o = orientedFor(src, g)
                val c = GeometryOps.crop(o, g.crop)
                AutoEnhance.analyze(c)
            }
            lastAnalysis = g to a
            return a
        } finally {
            analyzing = false
        }
    }

    private var smartJob: Job? = null

    /** One smart-tool action at a time, so a quick double tap can't apply Auto twice. */
    private fun smart(block: suspend () -> Unit) {
        if (smartJob?.isActive == true) return
        smartJob = viewModelScope.launch { block() }
    }

    fun toggleAuto() {
        smart {
            if (state.autoTone != null) {
                edit { it.copy(autoTone = null) }
            } else {
                val a = analysis() ?: return@smart
                edit {
                    it.copy(
                        autoTone = AutoEnhance.tone(a),
                        autoAmount = 1f,
                        sharpen = it.sharpen ?: AutoEnhance.smartSharpen(a),
                    )
                }
            }
        }
    }

    fun toggleSharpen() {
        smart {
            if (state.sharpen != null) {
                edit { it.copy(sharpen = null) }
            } else {
                val a = analysis() ?: return@smart
                edit { it.copy(sharpen = AutoEnhance.smartSharpen(a)) }
            }
        }
    }

    fun resetAll() = edit { EditState() }

    /** Background blur on/off (starts at an f/2 look). */
    fun toggleBlur() = edit { it.copy(bokeh = if (it.bokeh > 0f) 0f else com.emaginator.app.imaging.Bokeh.strengthFor(2f)) }

    /** Finds the subject once per framing (shared by the background blur and subject / background edits). */
    private suspend fun subjectFor(b: Bitmap, g: Geometry): Bokeh.Mask? {
        val cached = maskFor
        if (cached != null && cached.first == g) return cached.second
        return Bokeh.subjectMask(b).also { maskFor = g to it }
    }

    /** Renders the lens blur at the requested strength around the subject. */
    private suspend fun withBlur(b: Bitmap, mask: Bokeh.Mask?, strength: Float): Bitmap {
        if (mask == null) { blurStatus = "No subject found to keep sharp"; return b }
        blurStatus = null
        return runCatching { com.emaginator.app.imaging.Bokeh.render(b, mask, strength) }
            .onFailure { blurStatus = "Background blur failed" }
            .getOrDefault(b)
    }

    // ---------------------------------------------------------------- curves, colour, local edits

    /** Live change to curves / HSL; [commit] when the gesture ends. */
    fun previewGrade(f: (Grade) -> Grade) = preview { it.copy(grade = f(it.grade)) }

    fun addLocal(shape: MaskShape) {
        val id = (state.locals.maxOfOrNull { it.id } ?: 0) + 1
        // Starts with a visible but gentle change, so you can see where the mask is.
        edit { it.copy(locals = it.locals + LocalEdit(id, shape, Adjustments(exposure = 0.25f))) }
        selectedLocal = id
    }

    fun previewLocal(id: Int, f: (LocalEdit) -> LocalEdit) =
        preview { s -> s.copy(locals = s.locals.map { if (it.id == id) f(it) else it }) }

    fun removeLocal(id: Int) {
        edit { s -> s.copy(locals = s.locals.filterNot { it.id == id }) }
        if (selectedLocal == id) selectedLocal = state.locals.lastOrNull()?.id
    }

    fun copyEdit() { EditClipboard.state = state }

    /** Applies the copied edit to this photo, keeping this photo's own crop and rotation. */
    fun pasteEdit() {
        val c = EditClipboard.state ?: return
        edit { c.copy(geometry = it.geometry, cropRatio = it.cropRatio) }
        selectedLocal = state.locals.lastOrNull()?.id
    }

    // ---------------------------------------------------------------- geometry helpers

    /** Rotating swaps a locked crop's shape (4:5 becomes 5:4) and re-centres it. */
    fun rotate() = edit { s ->
        val turns = (s.geometry.quarterTurns + 1) % 4
        val ratio = s.cropRatio?.let { 1f / it }
        val crop = ratio?.let { centredCrop(it, orientedAspect(turns)) } ?: NRect.Full
        s.copy(geometry = s.geometry.copy(quarterTurns = turns, crop = crop), cropRatio = ratio)
    }

    fun flip() = edit { s -> s.copy(geometry = s.geometry.copy(flipH = !s.geometry.flipH, crop = NRect.Full)) }

    /** Aspect of the oriented (uncropped) preview image, width / height. */
    fun orientedAspect(turns: Int = state.geometry.quarterTurns): Float {
        val src = previewSrc ?: return 1f
        return if (turns % 2 != 0) src.height.toFloat() / src.width else src.width.toFloat() / src.height
    }

    private fun centredCrop(ratio: Float, imgAspect: Float): NRect {
        // In normalised units: width_n * imgW / (height_n * imgH) = ratio
        val rn = ratio / imgAspect
        val (w, h) = if (rn >= 1f) 1f to 1f / rn else rn to 1f
        val l = (1f - w) / 2f; val t = (1f - h) / 2f
        return NRect(l, t, l + w, t + h)
    }

    /** Largest centred crop with the given image-space ratio (null = free). */
    fun applyCropRatio(ratio: Float?) {
        if (ratio == null) { edit { it.copy(cropRatio = null) }; return }
        val crop = centredCrop(ratio, orientedAspect())
        edit { it.copy(cropRatio = ratio, geometry = it.geometry.copy(crop = crop)) }
    }

    // ---------------------------------------------------------------- export

    /**
     * Pixels we can process at once. The pipeline keeps about 9 bytes per pixel on the Java heap
     * (pixels + luminance); bitmaps themselves live in native memory on Android 8+.
     */
    private fun exportPixelBudget(): Long {
        val rt = Runtime.getRuntime()
        val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
        return (free * 0.8 / 10.0).toLong().coerceAtLeast(4_000_000L)
    }

    /**
     * Decodes the original again at full resolution, applies the edit and saves it with the original's
     * EXIF (date, camera, lens, location), colour space and, on Android 14+, its Ultra HDR gain map.
     * Returns the saved Uri (cached if unchanged).
     */
    suspend fun export(): Uri? {
        val s = state
        if (s == savedState && savedUri != null) return savedUri
        val uri = loadedUri ?: return null
        val ctx = getApplication<Application>()
        saving = true
        exportNote = null
        return try {
            val (w0, h0) = BitmapIO.dimensions(ctx, uri) ?: return null
            val nativePx = w0.toLong() * h0
            val budget = exportPixelBudget()
            val edge = if (nativePx <= budget) Int.MAX_VALUE
            else (max(w0, h0) * sqrt(budget.toDouble() / nativePx)).toInt()
            val src = BitmapIO.decode(ctx, uri, edge) ?: return null
            val exif = BitmapIO.readExif(ctx, uri)
            val adj = s.effective()
            val previewMask = maskFor?.takeIf { it.first == s.geometry }
            val out = withContext(Dispatchers.Default) {
                val g0 = GeometryOps.apply(src, s.geometry)
                if (g0 !== src) src.recycle()
                val gainmap = PixelIO.gainmapOf(g0)
                // Reuse the subject found on the preview so the save matches what you saw.
                val m = if (!s.needsSubject) null else if (previewMask != null) previewMask.second else Bokeh.subjectMask(g0)
                val g = if (s.bokeh > 0.01f && m != null) Bokeh.render(g0, m, s.bokeh) else g0
                val r = ImageEngine.process(g, adj, s.grade, s.locals, m)
                // The gain map brightens highlights on HDR screens. It no longer fits a blurred background
                // or a black-and-white render, so those are saved as SDR.
                val keepHdr = s.bokeh <= 0.01f && adj.mono <= 0f && adj.xray <= 0f
                if (keepHdr) PixelIO.attachGainmap(r, gainmap)
                if (g !== g0) g.recycle()
                g0.recycle()
                r
            }
            if (edge != Int.MAX_VALUE) {
                fun mp(px: Long) = String.format(java.util.Locale.US, "%.0f MP", px / 1e6)
                exportNote = "Saved at ${mp(out.width.toLong() * out.height)}: the full ${mp(nativePx)} needs more memory than this phone gives apps"
            }
            val saved = BitmapIO.saveJpeg(ctx, out, "EMG_EDIT", exif = exif)
            out.recycle()
            if (saved != null) { savedState = s; savedUri = saved }
            saved
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            saving = false
        }
    }

    fun release() {
        loadJob?.cancel()
        loadedUri = null
        previewSrc = null; previewFast = null; oriented = null; orientedKey = null; orientedFast = null; orientedFastKey = null
        histogram = null; selectedLocal = null
        rendered = null; original = null; ambient = null
        lookThumbs.clear()
        lastAnalysis = null
        maskFor = null
        requests.value = null
    }
}
