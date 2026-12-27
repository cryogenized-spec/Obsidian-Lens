package com.obsidianlens.feature.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import android.graphics.Color as NativeColor
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.RectF
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream
import kotlin.math.min
import kotlin.math.hypot

private const val MAX_DOCUMENT_PAGES=10
private enum class DocumentFilter(val title:String){ ORIGINAL("Original"),GRAY("Grayscale"),CONTRAST("High contrast") }
private enum class PageFormat(val title:String,val width:Int,val height:Int){ A4("A4",595,842),LETTER("Letter",612,792) }
private data class DocumentPage(val uri:Uri,val corners:List<DocumentPoint> = DocumentGeometry.full,
    val rotation:Int=0,val filter:DocumentFilter=DocumentFilter.ORIGINAL)

private fun rotateDocument(source:Bitmap,degrees:Int):Bitmap =
    if(degrees%360==0)source else Bitmap.createBitmap(source,0,0,source.width,source.height,Matrix().apply{postRotate(degrees.toFloat())},true)

private fun scanDocument(source:Bitmap,page:DocumentPage,maxSide:Int):Bitmap{
    val (w,h)=DocumentGeometry.dimensions(page.corners,source.width,source.height,maxSide)
    val pixels=page.corners.flatMap{listOf(it.x*source.width,it.y*source.height)}.toFloatArray()
    val target=floatArrayOf(0f,0f,w.toFloat(),0f,w.toFloat(),h.toFloat(),0f,h.toFloat())
    val transform=Matrix()
    check(transform.setPolyToPoly(pixels,0,target,0,4)){"Invalid perspective"}
    val out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    val c=NativeCanvas(out);c.drawColor(NativeColor.WHITE)
    val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    if(page.filter!=DocumentFilter.ORIGINAL){
        val cm=ColorMatrix().apply{setSaturation(0f)}
        if(page.filter==DocumentFilter.CONTRAST){
            val gain=1.55f;val shift=128f*(1f-gain)
            cm.postConcat(ColorMatrix(floatArrayOf(gain,0f,0f,0f,shift,0f,gain,0f,0f,shift,0f,0f,gain,0f,shift,0f,0f,0f,1f,0f)))
        }
        paint.colorFilter=ColorMatrixColorFilter(cm)
    }
    c.drawBitmap(source,transform,paint)
    return out
}

private fun exportDocument(context:Context,pages:List<DocumentPage>,format:PageFormat,landscape:Boolean,stream:OutputStream){
    require(pages.isNotEmpty()&&pages.size<=MAX_DOCUMENT_PAGES&&pages.all{DocumentGeometry.valid(it.corners)&&it.uri.scheme=="content"})
    val pdf=PdfDocument()
    val rendered=mutableListOf<Bitmap>()
    // Keep bounded corrected pages until PDF serialization finishes; release source photos immediately.
    try{
        pages.forEachIndexed{index,page->
            val decoded=decodeLocalPhoto(context,page.uri,2048)
            val rotated=rotateDocument(decoded,page.rotation)
            if(rotated!==decoded)decoded.recycle()
            val corrected=try{scanDocument(rotated,page,1500)}finally{rotated.recycle()}
            rendered.add(corrected)
            run{
                val width=if(landscape)format.height else format.width
                val height=if(landscape)format.width else format.height
                val pdfPage=pdf.startPage(PdfDocument.PageInfo.Builder(width,height,index+1).create())
                try{
                    val c=pdfPage.canvas;c.drawColor(NativeColor.WHITE)
                    val margin=18f
                    val scale=min((width-2*margin)/corrected.width,(height-2*margin)/corrected.height)
                    val w=corrected.width*scale;val h=corrected.height*scale
                    val left=(width-w)/2;val top=(height-h)/2
                    c.drawBitmap(corrected,null,RectF(left,top,left+w,top+h),Paint(Paint.FILTER_BITMAP_FLAG))
                }finally{pdf.finishPage(pdfPage)}
            }
        }
        pdf.writeTo(stream)
    }finally{try{pdf.close()}finally{rendered.forEach{it.recycle()}}}
}

@Composable
fun DocumentStudioScreen(initialUri:Uri?=null,onBack:()->Unit){
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    var pages by remember{mutableStateOf(listOfNotNull(initialUri?.let{DocumentPage(it)}))}
    var selected by remember{mutableIntStateOf(0)}
    var source by remember{mutableStateOf<Bitmap?>(null)}
    var corrected by remember{mutableStateOf<Bitmap?>(null)}
    var preview by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf<String?>(null)}
    var format by remember{mutableStateOf(PageFormat.A4)}
    var landscape by remember{mutableStateOf(false)}
    val active=pages.getOrNull(selected)
    LaunchedEffect(active?.uri,active?.rotation){
        source=null;corrected=null;preview=false
        if(active!=null){
            loading=true
            try{source=withContext(Dispatchers.IO){
                val b=decodeLocalPhoto(context,active.uri,1200)
                rotateDocument(b,active.rotation).also{if(it!==b)b.recycle()}
            }}catch(e:CancellationException){throw e}
            catch(_:Exception){message="Unable to open this page. Replace or remove it."}
            finally{loading=false}
        }
    }
    LaunchedEffect(active?.corners,active?.filter,source,preview){
        val b=source
        if(preview && active!=null && b!=null){
            corrected=null
            try{corrected=withContext(Dispatchers.Default){scanDocument(b,active,1000)}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){message="Unable to preview. Check the corner positions."}
        }else corrected=null
    }
    fun updatePage(transform:(DocumentPage)->DocumentPage){
        if(selected in pages.indices)pages=pages.mapIndexed{i,p->if(i==selected)transform(p) else p}
    }
    fun movePage(other:Int){
        if(other !in pages.indices||selected !in pages.indices)return
        val next=pages.toMutableList();val item=next.removeAt(selected);next.add(other,item)
        pages=next;selected=other
    }
    val addPicker=rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_DOCUMENT_PAGES)){uris->
        val additions=uris.filter{it.scheme=="content"}.take(MAX_DOCUMENT_PAGES-pages.size)
        if(additions.isNotEmpty()){
            val first=pages.size;pages=pages+additions.map{DocumentPage(it)};selected=first;preview=false
        }
        if(uris.size>additions.size)message="A document can contain up to $MAX_DOCUMENT_PAGES pages."
    }
    val replacePicker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri->
        if(uri?.scheme=="content"){updatePage{DocumentPage(uri)};preview=false}
    }
    val request=PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    fun runExport(action:suspend(List<DocumentPage>,PageFormat,Boolean)->Unit){
        if(busy||pages.isEmpty()||pages.any{!DocumentGeometry.valid(it.corners)})return
        val snapshot=pages.toList();val pageFormat=format;val isLandscape=landscape
        busy=true;message=null
        scope.launch{
            try{action(snapshot,pageFormat,isLandscape)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){message="PDF export failed. Check page images and storage."}
            finally{busy=false}
        }
    }
    val savePicker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")){uri->
        if(uri!=null)runExport{snapshot,pageFormat,wide->
            // Build the PDF in the app's cache first. Only write to the chosen destination once
            // every page has decoded and the complete PDF has been produced.
            withContext(Dispatchers.IO){
                val staged=java.io.File.createTempFile("document_",".pdf",context.cacheDir)
                try{
                    staged.outputStream().use{exportDocument(context,snapshot,pageFormat,wide,it)}
                    context.contentResolver.openOutputStream(uri,"wt")?.use{out->staged.inputStream().use{it.copyTo(out)}}?:throw IOException("Cannot write PDF")
                }finally{staged.delete()}
            }
            message="PDF saved."
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().padding(horizontal=12.dp,vertical=6.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick=onBack,enabled=!busy){Icon(Icons.AutoMirrored.Rounded.ArrowBack,"Back")}
            Text("Document studio",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            Text("${pages.size}/$MAX_DOCUMENT_PAGES",style=MaterialTheme.typography.labelMedium)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
            Button(onClick={addPicker.launch(request)},enabled=!busy&&pages.size<MAX_DOCUMENT_PAGES){Text("Add pages")}
            if(active!=null)OutlinedButton(onClick={replacePicker.launch(request)},enabled=!busy){Text("Replace")}
            Spacer(Modifier.weight(1f))
            if(active!=null)TextButton(onClick={preview=!preview},enabled=!busy&&source!=null){Text(if(preview)"Edit corners" else "Preview")}
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
            pages.forEachIndexed{i,_->FilterChip(selected=i==selected,onClick={selected=i;preview=false},label={Text("Page ${i+1}")},enabled=!busy)}
        }
        Text(if(preview)"Corrected page preview" else "Drag the four corner handles to the document edges.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
            val shown=if(preview)corrected else source
            if(loading||busy||(preview&&corrected==null&&source!=null))CircularProgressIndicator()
            else if(shown!=null&&active!=null){
                val ratio=shown.width.toFloat()/shown.height
                val w=minOf(maxWidth,maxHeight*ratio);val h=w/ratio
                Box(Modifier.width(w).height(h)){
                    Image(remember(shown){shown.asImageBitmap()},"Document page",Modifier.matchParentSize(),contentScale=ContentScale.FillBounds)
                    if(!preview){
                        val accent=MaterialTheme.colorScheme.primary
                        val latestCorners by rememberUpdatedState(active.corners)
                        Canvas(Modifier.matchParentSize().testTag("document_corner_canvas").pointerInput(active.uri,active.rotation,selected,busy){
                            var handle=-1
                            detectDragGestures(
                                onDragStart={p->
                                    if(!busy){
                                        val point=DocumentPoint((p.x/size.width).coerceIn(0f,1f),(p.y/size.height).coerceIn(0f,1f))
                                        val nearest=latestCorners.indices.minByOrNull{i->hypot(latestCorners[i].x-point.x,latestCorners[i].y-point.y)}
                                        handle=nearest?:-1
                                    }
                                },
                                onDragCancel={handle=-1},onDragEnd={handle=-1},
                                onDrag={change,_->change.consume();if(handle in 0..3){
                                    val p=DocumentPoint((change.position.x/size.width).coerceIn(0f,1f),(change.position.y/size.height).coerceIn(0f,1f))
                                    updatePage{page->
                                        val next=page.corners.toMutableList().apply{set(handle,p)}
                                        if(DocumentGeometry.valid(next))page.copy(corners=next) else page
                                    }
                                }},
                            )
                        }){
                            val pts=active.corners.map{Offset(it.x*size.width,it.y*size.height)}
                            val outline=Path().apply{moveTo(pts[0].x,pts[0].y);pts.drop(1).forEach{lineTo(it.x,it.y)};close()}
                            drawPath(outline,accent.copy(alpha=.18f));drawPath(outline,accent,style=Stroke(width=2.dp.toPx()))
                            pts.forEach{p->drawCircle(Color.White,7.dp.toPx(),p);drawCircle(accent,5.dp.toPx(),p)}
                        }
                    }
                }
            }else Text(if(pages.isEmpty())"Add photos of your documents to begin." else "No page preview available.",style=MaterialTheme.typography.bodyMedium)
        }
        if(active!=null){
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                TextButton(onClick={updatePage{it.copy(rotation=(it.rotation+90)%360,corners=DocumentGeometry.full)};preview=false},enabled=!busy){Text("Rotate 90°")}
                TextButton(onClick={updatePage{it.copy(corners=DocumentGeometry.full)}},enabled=!busy){Text("Reset corners")}
                TextButton(onClick={movePage(selected-1)},enabled=!busy&&selected>0){Text("Move up")}
                TextButton(onClick={movePage(selected+1)},enabled=!busy&&selected<pages.lastIndex){Text("Move down")}
                TextButton(onClick={pages=pages.filterIndexed{i,_->i!=selected};selected=selected.coerceAtMost(pages.lastIndex.coerceAtLeast(0));preview=false},enabled=!busy){Text("Remove")}
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                DocumentFilter.entries.forEach{filter->FilterChip(selected=active.filter==filter,onClick={updatePage{it.copy(filter=filter)};preview=true},label={Text(filter.title)},enabled=!busy)}
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
            PageFormat.entries.forEach{f->FilterChip(selected=format==f,onClick={format=f},label={Text(f.title)},enabled=!busy)}
            FilterChip(selected=!landscape,onClick={landscape=false},label={Text("Portrait")},enabled=!busy)
            FilterChip(selected=landscape,onClick={landscape=true},label={Text("Landscape")},enabled=!busy)
        }
        message?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick={savePicker.launch(toolOutputName("Document","pdf"))},enabled=!busy&&pages.isNotEmpty(),modifier=Modifier.weight(1f)){Text("Save PDF")}
            Button(onClick={runExport{snapshot,pageFormat,wide->
                val uri=withContext(Dispatchers.IO){stageToolShare(context,toolOutputName("Document","pdf")){exportDocument(context,snapshot,pageFormat,wide,it)}}
                shareToolOutput(context,uri,"application/pdf","Share document")
            }},enabled=!busy&&pages.isNotEmpty(),modifier=Modifier.weight(1f)){Text("Share PDF")}
        }
    }
}
