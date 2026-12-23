package com.example.pokemonscanner

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("card-lens", MODE_PRIVATE) }
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private lateinit var body: LinearLayout
    private var scan: Bitmap? = null
    private var name = ""
    private var number = ""
    private var rawText = ""
    private var operation: Job? = null
    private val captureFile by lazy { File(filesDir, "captures/camera.jpg").apply { parentFile?.mkdirs() } }
    private val scanFile by lazy { File(filesDir, "captures/scan.jpg").apply { parentFile?.mkdirs() } }
    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success) loadImage(Uri.fromFile(captureFile))
    }
    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) loadImage(uri)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        name=prefs.getString("draftName", "")!!; number=prefs.getString("draftNumber", "")!!
        rawText=prefs.getString("draftText", "")!!
        if (scanFile.exists()) scan=BitmapFactory.decodeFile(scanFile.path)
        home()
    }
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private fun api(): CardApi = CardApi(prefs.getString("backend", "http://10.0.2.2:8080")!!, prefs.getString("token", "")!!)
    private fun screen(title: String, subtitle: String) {
        val scroll=ScrollView(this).apply { setBackgroundColor(Color.rgb(244,245,239)); isFillViewport=true }
        body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(22),dp(24),dp(22),dp(32)) }
        scroll.addView(body)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom); insets
        }
        setContentView(scroll)
        text("CARD LENS  /  POKÉMON",12,Color.rgb(18,106,87))
        text(title,30,Color.rgb(19,38,33),true)
        text(subtitle,15)
        gap()
    }
    private fun gap() { body.addView(Space(this),LinearLayout.LayoutParams(1,dp(12))) }
    private fun text(value: String, size: Int=16, colour: Int=Color.DKGRAY, bold: Boolean=false): TextView {
        val view=TextView(this).apply {
            text=value; textSize=size.toFloat(); setTextColor(colour)
            setPadding(0,dp(5),0,dp(5)); if(bold) setTypeface(null,Typeface.BOLD)
            setTextIsSelectable(true)
        }
        body.addView(view); return view
    }
    private fun button(label: String, action: () -> Unit) {
        body.addView(Button(this).apply { text=label; isAllCaps=false; setOnClickListener { action() } },
            LinearLayout.LayoutParams(-1,dp(54)).apply { topMargin=dp(6) })
    }
    private fun edit(label: String, value: String, secret: Boolean=false): EditText {
        text(label,13,Color.rgb(18,106,87),true)
        return EditText(this).apply {
            setText(value); setSingleLine(true)
            inputType=if(secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
            body.addView(this,LinearLayout.LayoutParams(-1,dp(52)))
        }
    }
    private fun picture(bitmap: Bitmap, height: Int=300) {
        body.addView(ImageView(this).apply { setImageBitmap(bitmap); adjustViewBounds=true; scaleType=ImageView.ScaleType.FIT_CENTER; contentDescription="Card image" },LinearLayout.LayoutParams(-1,dp(height)))
    }
    private fun rememberDraft() { prefs.edit().putString("draftName",name).putString("draftNumber",number).putString("draftText",rawText).apply() }
    private fun runTask(label: String, back: () -> Unit = { home() }, work: suspend () -> Unit) {
        operation?.cancel()
        screen(label,"Please wait. Your scan stays on this device.")
        body.addView(ProgressBar(this))
        button("Cancel") { operation?.cancel(); back() }
        operation=lifecycleScope.launch {
            try { work() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                screen("Couldn’t complete this step",e.message ?: "Unexpected error")
                button("Retry") { runTask(label,back,work) }
                button("Back") { back() }
                button("Backend settings") { settings() }
            }
        }
    }
    private fun home() {
        screen("A closer look at your cards.","Scan a card, confirm the match, then explore its price guide.")
        scan?.let { picture(it,220); button("Continue last scan") { review() } }
        button("Scan with camera") {
            try {
                camera.launch(FileProvider.getUriForFile(this,"$packageName.files",captureFile))
            } catch (e: Exception) { Toast.makeText(this,"No camera app available. Choose a photo instead.",Toast.LENGTH_LONG).show() }
        }
        button("Choose a card photo") { picker.launch("image/*") }
        button("Enter card details manually") { name="";number="";rawText="";scan=null;scanFile.delete();rememberDraft();review() }
        button("Saved price guides") { history() }
        button("Backend settings") { settings() }
        text("English cards • Confirmation required • Source availability may vary",12)
        if(!BuildConfig.DEBUG && prefs.getString("backend","").isNullOrBlank()) text("Set your HTTPS backend address before searching.",14)
    }
    private fun settings() {
        screen("Connect your backend","Run the included service, then enter its address. The emulator uses 10.0.2.2 to reach your computer.")
        val address=edit("Backend URL",prefs.getString("backend","http://10.0.2.2:8080")!!)
        val key=edit("API token (if configured)",prefs.getString("token","")!!,true)
        button("Save and test connection") {
            prefs.edit().putString("backend",address.text.toString().trim().trimEnd('/')).putString("token",key.text.toString()).apply()
            runTask("Testing connection",{ settings() }) { api().get("/health"); home(); Toast.makeText(this@MainActivity,"Connected",Toast.LENGTH_SHORT).show() }
        }
        button("Back") { home() }
    }
    private fun loadImage(uri: Uri) {
        runTask("Preparing your photo") {
            val bitmap=withContext(Dispatchers.IO) {
                val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,options) }
                require(options.outWidth>0 && options.outHeight>0) { "Cannot read this image" }
                val opts=BitmapFactory.Options().apply { inSampleSize = 1 }
                while(options.outWidth/opts.inSampleSize>2200 || options.outHeight/opts.inSampleSize>3000) opts.inSampleSize*=2
                val decoded=contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,opts) } ?: error("Cannot decode this photo")
                val orientation=contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL) } ?: 1
                val matrix=Matrix()
                when(orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                    ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f,1f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f,-1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f);matrix.postScale(-1f,1f) }
                    ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f);matrix.postScale(-1f,1f) }
                }
                Bitmap.createBitmap(decoded,0,0,decoded.width,decoded.height,matrix,true)
            }
            crop(bitmap)
        }
    }
    private fun crop(bitmap: Bitmap) {
        screen("Frame the card","Drag the four green corners to the card edges. Keep the name at the top.")
        val cropper=CardCropView(this,bitmap)
        body.addView(cropper,LinearLayout.LayoutParams(-1,dp(440)))
        button("Rotate photo") {
            val rotated=Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,Matrix().apply { postRotate(90f) },true)
            crop(rotated)
        }
        button("Read this card") {
            try { scan=cropper.crop(); ocr() }
            catch(e: Exception) { Toast.makeText(this,e.message,Toast.LENGTH_LONG).show() }
        }
        button("Cancel") { home() }
    }
    private fun ocr() {
        val bitmap=scan ?: return
        runTask("Reading your card",{ crop(bitmap) }) {
            withContext(Dispatchers.IO) { scanFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG,94,it) } }
            val full=recognizer.process(InputImage.fromBitmap(bitmap,0)).await()
            val bottom=Bitmap.createBitmap(bitmap,0,bitmap.height*3/4,bitmap.width,bitmap.height-bitmap.height*3/4)
            val lower=recognizer.process(InputImage.fromBitmap(bottom,0)).await()
            rawText=full.text
            number=CardNumbers.find(lower.text).ifBlank { CardNumbers.find(full.text) }
            val lines=full.textBlocks.flatMap { it.lines }
            name=lines.filter { (it.boundingBox?.top ?: Int.MAX_VALUE)<bitmap.height*.23 && it.text.length>=3 }
                .sortedBy { it.boundingBox?.top ?: Int.MAX_VALUE }
                .map { it.text.replace(Regex("(?i)\\bHP\\s*\\d+\\b|\\b\\d+\\s*HP\\b"),"").trim() }
                .firstOrNull { it.isNotBlank() && !it.matches(Regex("(?i)(basic|stage\\s*[12]|trainer|energy|evolves.*)")) } ?: ""
            rememberDraft(); review()
        }
    }
    private fun review() {
        screen("Check the scan","Correct the card name and number before searching. Small print may need another photo.")
        scan?.let { picture(it,240) }
        val nameInput=edit("Card name",name)
        val numberInput=edit("Printed number (optional)",number)
        button("Find matching cards") {
            name=nameInput.text.toString().trim();number=numberInput.text.toString().trim();rememberDraft()
            if(name.isBlank()) { nameInput.error="Enter the card name"; return@button }
            searchPokemon()
        }
        button("Show all recognised text") { AlertDialog.Builder(this).setTitle("Recognised text").setMessage(rawText.ifBlank { "No text recognised" }).setPositiveButton("Done",null).show() }
        button("Use a Pokémon detail URL") {
            name=nameInput.text.toString().trim();number=numberInput.text.toString().trim();rememberDraft()
            val input=EditText(this).apply { hint="https://www.pokemon.com/uk/…" }
            AlertDialog.Builder(this).setTitle("Selected card URL").setView(input).setPositiveButton("Review") { _,_ ->
                confirmPokemon(JSONObject().put("url",input.text.toString().trim()).put("name",name),null)
            }.setNegativeButton("Cancel",null).show()
        }
        button("Start again") { home() }
    }
    private data class Candidate(val json: JSONObject, val bitmap: Bitmap?, val distance: Int)
    private fun searchPokemon(page: String="") {
        runTask("Finding card candidates",{ review() }) {
            val result=if(page.isBlank()) api().get("/pokemon/search","name" to name) else api().get("/pokemon/search","page" to page)
            val cards=result.getJSONArray("cards")
            val candidates=mutableListOf<Candidate>()
            for(i in 0 until cards.length()) {
                currentCoroutineContext().ensureActive()
                val card=cards.getJSONObject(i)
                val bitmap=try { if(card.optString("imageUrl").isNotBlank()) api().image(card.getString("imageUrl")) else null }
                    catch(e: CancellationException) { throw e } catch(e: Exception) { null }
                val distance=if(bitmap!=null && scan!=null) withContext(Dispatchers.Default) { ImageRanker.distance(scan!!,bitmap) } else Int.MAX_VALUE
                candidates.add(Candidate(card,bitmap,distance))
            }
            screen("Choose your card","Candidates are ranked by visual similarity. Check the artwork and printed number; ranking is not a confidence percentage.")
            scan?.let { text("Your scan",14);picture(it,180) }
            if(candidates.isEmpty()) text("No cards found. Check the name, or try a detail URL. The source may also have changed its layout.")
            for(candidate in candidates.sortedBy { it.distance }) {
                gap();candidate.bitmap?.let { picture(it,250) }
                text(candidate.json.optString("name"),20, bold=true)
                if(candidate.bitmap==null) text("Reference image unavailable. Open the source to verify.",13)
                button("Review this match") { confirmPokemon(candidate.json,candidate.bitmap) }
                button("Open card source") { open(candidate.json.getString("url")) }
            }
            if(result.optString("next").isNotBlank()) button("Next results page") { searchPokemon(result.getString("next")) }
            button("Edit scan details") { review() }
        }
    }
    private fun confirmPokemon(candidate: JSONObject, reference: Bitmap?) {
        runTask("Reading card metadata",{ review() }) {
            val card=api().get("/pokemon/card","url" to candidate.getString("url"))
            if(card.optString("name").isBlank()) card.put("name",name)
            screen("Is this your card?","Confirm the set and number before looking up prices.")
            scan?.let { text("Your scan",14); picture(it,180) }
            reference?.let { text("Reference card",14);picture(it,220) }
            text(card.getString("name"),24,bold=true)
            text("${card.getString("set")} · ${card.getString("numberText")}",18)
            if(number.isNotBlank() && !CardNumbers.equivalent(number,card.getString("number"))) text("Number differs from scan: $number. Verify carefully.",16,Color.rgb(160,60,20),true)
            button("Confirm card and copy link") {
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Pokémon card",card.getString("url")))
                searchPrices(card)
            }
            button("View source") { open(card.getString("url")) }
            button("Choose another card") { searchPokemon() }
        }
    }
    private fun searchPrices(card: JSONObject) {
        runTask("Finding price guides",{ review() }) {
            val response=api().get("/prices/search","name" to card.getString("name"),"number" to card.getString("number"))
            val products=response.getJSONArray("products")
            screen("Confirm the edition","Your card: ${card.getString("name")} · ${card.getString("set")} · ${card.getString("numberText")}")
            text("Check set, language, holo/reverse-holo and any edition stamp. The same artwork may have several price guides.")
            if(products.length()==0) text("No products found. Open PriceCharting to identify the correct product, then paste its URL below.")
            for(i in 0 until products.length()) {
                val product=products.getJSONObject(i)
                gap();text(product.getString("name"),20,bold=true);text(product.optString("set"),15)
                button("Select this edition") { confirmEdition(card,product) }
                button("View product") { open(product.getString("url")) }
            }
            button("Use a PriceCharting product URL") {
                val input=EditText(this).apply { hint="https://www.pricecharting.com/game/…" }
                AlertDialog.Builder(this@MainActivity).setTitle("Product URL").setView(input).setPositiveButton("Review") { _,_ ->
                    confirmEdition(card,JSONObject().put("name","Manually selected product").put("url",input.text.toString().trim()).put("set",""))
                }.setNegativeButton("Cancel",null).show()
            }
            button("Back to scan") { review() }
        }
    }
    private fun confirmEdition(card: JSONObject, product: JSONObject) {
        AlertDialog.Builder(this).setTitle("Confirm price guide")
            .setMessage("Scanned card: ${card.getString("name")} — ${card.getString("set")} ${card.getString("numberText")}\n\nSelected: ${product.getString("name")} ${product.optString("set")}\n\nDoes the exact printing match?")
            .setPositiveButton("Confirm") { _,_ -> fetchPrices(card,product.getString("url")) }
            .setNegativeButton("Choose another",null).show()
    }
    private fun fetchPrices(card: JSONObject, url: String) {
        runTask("Loading full price guide",{ searchPrices(card) }) {
            val result=api().get("/prices/card","url" to url)
            // Do not save until the fetched product title is reviewed, including redirect targets.
            screen("Verify the product title",result.getString("title"))
            text("Compare with ${card.getString("name")} · ${card.getString("set")} · ${card.getString("numberText")}")
            button("Matches — show prices") {
                val snapshot=JSONObject().put("card",card).put("guide",result)
                val existing=JSONArray(prefs.getString("history","[]"))
                val updated=JSONArray().put(snapshot)
                for(i in 0 until minOf(existing.length(),49)) updated.put(existing.getJSONObject(i))
                prefs.edit().putString("history",updated.toString()).apply()
                priceScreen(snapshot)
            }
            button("Choose another edition") { searchPrices(card) }
        }
    }
    private fun priceScreen(snapshot: JSONObject) {
        val card=snapshot.getJSONObject("card");val guide=snapshot.getJSONObject("guide")
        screen("Your card’s price guide",guide.getString("title"))
        text("${card.getString("set")} · ${card.getString("numberText")}",17,bold=true)
        text("Retrieved ${guide.getString("retrievedAt")}",12)
        text(guide.optString("currencyNote"),12)
        val rows=guide.getJSONArray("prices")
        for(i in 0 until rows.length()) {
            val row=rows.getJSONObject(i)
            val line=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;setPadding(dp(14),dp(12),dp(14),dp(12));setBackgroundColor(if(i%2==0) Color.WHITE else Color.rgb(233,238,230)) }
            line.addView(TextView(this).apply { text=row.getString("grade");textSize=16f;setTextColor(Color.DKGRAY) },LinearLayout.LayoutParams(0,-2,1f))
            line.addView(TextView(this).apply { text=if(row.optBoolean("available",true)) row.getString("price") else "Unavailable";textSize=16f;setTypeface(null,Typeface.BOLD);setTextColor(Color.rgb(18,106,87));gravity=Gravity.END })
            body.addView(line)
        }
        text("Price-guide estimates, not an appraisal or a guaranteed sale price. This app does not grade your card.",12)
        button("Refresh prices") { fetchPrices(card,guide.getString("url")) }
        button("Open PriceCharting") { open(guide.getString("url")) }
        button("Open Pokémon card") { open(card.getString("url")) }
        button("Scan another card") { home() }
        button("Saved guides") { history() }
    }
    private fun history() {
        screen("Saved guides","Snapshots are stored on this device. Open a guide to refresh its prices.")
        val entries=JSONArray(prefs.getString("history","[]"))
        if(entries.length()==0) text("Your confirmed price guides will appear here.")
        for(i in 0 until entries.length()) {
            val entry=entries.getJSONObject(i);val guide=entry.getJSONObject("guide")
            button(guide.getString("title")) { priceScreen(entry) }
            text(guide.getString("retrievedAt"),12)
        }
        button("Delete all local scans and history") {
            AlertDialog.Builder(this).setTitle("Delete local data?").setMessage("Removes saved guides, camera photo and current scan from this device.")
                .setPositiveButton("Delete") { _,_ ->
                    prefs.edit().remove("history").remove("draftName").remove("draftNumber").remove("draftText").apply()
                    scanFile.delete();captureFile.delete();scan=null;name="";number="";rawText="";home()
                }.setNegativeButton("Cancel",null).show()
        }
        button("Home") { home() }
    }
    private fun open(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
        catch(e: Exception) { Toast.makeText(this,"No browser available",Toast.LENGTH_SHORT).show() }
    }
    override fun onDestroy() { super.onDestroy(); recognizer.close() }
}
