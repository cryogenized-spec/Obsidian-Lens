package com.obsidianlens.feature.editor

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import android.graphics.Color as NativeColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

private data class CollageSlot(val frame: CollageFrame,val uri: Uri? = null,val fit: Boolean = false,
    val zoom: Float = 1f,val panX: Float = 0f,val panY: Float = 0f)
private val canvasRatios = listOf("1:1" to 1f,"4:5" to 4f/5,"3:4" to 3f/4,"9:16" to 9f/16,"3:2" to 3f/2,"4:3" to 4f/3,"16:9" to 16f/9)
private val backgrounds = listOf("Black" to NativeColor.BLACK,"White" to NativeColor.WHITE,"Slate" to 0xff313745.toInt(),"Violet" to 0xff3d285d.toInt())
private fun framePath(f:CollageFrame,w:Float,h:Float,round:Float): Path = Path().apply {
    val b=RectF(f.left*w,f.top*h,f.right*w,f.bottom*h)
    when(f.shape) {
        CollageShape.ELLIPSE -> addOval(b,Path.Direction.CW)
        CollageShape.RECTANGLE -> addRoundRect(b,round.coerceAtMost(min(b.width(),b.height())/2),
            round.coerceAtMost(min(b.width(),b.height())/2),Path.Direction.CW)
        CollageShape.POLYGON -> { moveTo(f.points.first().x*w,f.points.first().y*h)
            f.points.drop(1).forEach{lineTo(it.x*w,it.y*h)}; close() }
    }
}
private fun drawFrame(canvas:NativeCanvas,slot:CollageSlot,bitmap:Bitmap?,w:Float,h:Float,spacing:Float,
                      round:Float,bg:Int,preview:Boolean,index:Int,selected:Boolean) {
    val f=slot.frame
    val b=RectF(f.left*w,f.top*h,f.right*w,f.bottom*h)
    val path=framePath(f,w,h,round)
    val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val state=canvas.save()
    canvas.clipPath(path)
    if(bitmap!=null) {
        val natural=if(slot.fit) min(b.width()/bitmap.width,b.height()/bitmap.height)
            else max(b.width()/bitmap.width,b.height()/bitmap.height)
        val iw=bitmap.width*natural*slot.zoom
        val ih=bitmap.height*natural*slot.zoom
        val dx=max(0f,(iw-b.width())/2)*slot.panX
        val dy=max(0f,(ih-b.height())/2)*slot.panY
        val x=b.centerX()-iw/2+dx;val y=b.centerY()-ih/2+dy
        paint.color=bg
        canvas.drawRect(b,paint)
        canvas.drawBitmap(bitmap,null,RectF(x,y,x+iw,y+ih),paint)
    } else {
        paint.color=if(preview) 0xff303646.toInt() else bg
        canvas.drawRect(b,paint)
        if(preview) {
            paint.color=NativeColor.WHITE;paint.textAlign=Paint.Align.CENTER
            paint.textSize=(min(b.width(),b.height())*.24f).coerceIn(10f,32f)
            canvas.drawText("${index+1}",b.centerX(),b.centerY()- (paint.ascent()+paint.descent())/2,paint)
        }
    }
    if(spacing>0) {
        paint.color=bg;paint.style=Paint.Style.STROKE;paint.strokeWidth=spacing
        canvas.drawPath(path,paint)
    }
    canvas.restoreToCount(state)
    if(preview && selected) {
        paint.style=Paint.Style.STROKE;paint.strokeWidth=3f;paint.color=0xffa9a8ff.toInt()
        canvas.drawPath(path,paint)
    }
}
private fun renderCollage(context:Context,slots:List<CollageSlot>,ratio:Float,edge:Int,gap:Float,corners:Float,bg:Int):Bitmap {
    require(slots.isNotEmpty() && slots.size<=CollageGeometry.MAX_FRAMES && slots.all{it.uri?.scheme=="content"})
    val (width,height)=CollageGeometry.dimensions(ratio,edge)
    val result=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
    val canvas=NativeCanvas(result);canvas.drawColor(bg)
    try {
        slots.forEachIndexed { index,slot ->
            val bitmap=decodeLocalPhoto(context,slot.uri!!,edge)
            try { drawFrame(canvas,slot,bitmap,width.toFloat(),height.toFloat(),gap*min(width,height),corners*min(width,height),bg,false,index,false) }
            finally { bitmap.recycle() }
        }
        return result
    } catch(e:Exception) { result.recycle();throw e }
}
private fun collageName(png:Boolean)="Collage_${UUID.randomUUID().toString().take(8)}.${if(png)"png" else "jpg"}"
private fun encodeCollage(bitmap:Bitmap,png:Boolean,stream:java.io.OutputStream) {
    if(!bitmap.compress(if(png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,92,stream)) throw IOException("Encoding failed")
}
private fun saveCollage(context:Context,bitmap:Bitmap,png:Boolean):Uri {
    check(Build.VERSION.SDK_INT>=29)
    val resolver=context.contentResolver
    val values=ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME,collageName(png))
        put(MediaStore.Images.Media.MIME_TYPE,if(png)"image/png" else "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/Obsidian Collages")
        put(MediaStore.Images.Media.IS_PENDING,1)
    }
    val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)?:throw IOException("Cannot create collage")
    try {
        resolver.openOutputStream(uri)?.use { encodeCollage(bitmap,png,it) }?:throw IOException("Cannot write collage")
        check(resolver.update(uri,ContentValues().apply{put(MediaStore.Images.Media.IS_PENDING,0)},null,null)>0)
        return uri
    } catch(e:Exception){runCatching{resolver.delete(uri,null,null)};throw e}
}
private fun shareCollage(context:Context,bitmap:Bitmap,png:Boolean):Uri {
    val dir=File(context.cacheDir,"sanitized_shares").apply{mkdirs()}
    val file=File(dir,collageName(png))
    try {
        file.outputStream().use{encodeCollage(bitmap,png,it)}
        return FileProvider.getUriForFile(context,"${context.packageName}.obsidian.shareprovider",file)
    } catch(e:Exception){file.delete();throw e}
}

@Composable
fun CollageEditorScreen(initialUri:Uri? = null,onBack:()->Unit,onSaved:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var pool by remember { mutableStateOf(listOfNotNull(initialUri)) }
    var slots by remember { mutableStateOf(CollageGeometry.presets.first().frames.mapIndexed{i,f->CollageSlot(f,pool.getOrNull(i))}) }
    var preset by remember { mutableStateOf(CollageGeometry.presets.first().name) }
    var custom by remember { mutableStateOf(false) }
    var drawing by remember { mutableStateOf(false) }
    var shape by remember { mutableStateOf(CollageShape.RECTANGLE) }
    var polygon by remember { mutableStateOf<List<CollagePoint>>(emptyList()) }
    var dragStart by remember { mutableStateOf<CollagePoint?>(null) }
    var dragEnd by remember { mutableStateOf<CollagePoint?>(null) }
    var selected by remember { mutableIntStateOf(0) }
    var ratio by remember { mutableFloatStateOf(1f) }
    var gap by remember { mutableFloatStateOf(.02f) }
    var corners by remember { mutableFloatStateOf(0f) }
    var bg by remember { mutableIntStateOf(NativeColor.BLACK) }
    var edge by remember { mutableIntStateOf(2048) }
    var png by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var pickerIndex by remember { mutableIntStateOf(0) }
    var pendingLegacyExport by remember { mutableStateOf(false) }
    // Local thumbnail cache is bounded to the current frame count, not the entire gallery.
    val thumbnails=remember { mutableStateMapOf<Uri,Bitmap>() }
    val uris=slots.mapNotNull{it.uri}.distinct()
    LaunchedEffect(uris) {
        thumbnails.keys.filter{it !in uris}.forEach{thumbnails.remove(it)}
        for(uri in uris) if(!thumbnails.containsKey(uri)) {
            try { thumbnails[uri]=withContext(Dispatchers.IO){decodeLocalPhoto(context,uri,384)} }
            catch(e:CancellationException){throw e}
            catch(_:Exception){message="One photo could not be opened. Replace its frame."}
        }
    }
    fun updateSlot(index:Int,transform:(CollageSlot)->CollageSlot) {
        if(index in slots.indices) slots=slots.mapIndexed{i,s->if(i==index)transform(s) else s}
    }
    fun swapPhoto(other:Int) {
        if(selected !in slots.indices || other !in slots.indices || other==selected)return
        val a=slots[selected];val b=slots[other]
        val next=slots.toMutableList()
        next[selected]=b.copy(frame=a.frame)
        next[other]=a.copy(frame=b.frame)
        slots=next;selected=other
    }
    fun addFrame(frame:CollageFrame) {
        if(slots.size>=CollageGeometry.MAX_FRAMES){message="Maximum 16 frames.";return}
        val unused=pool.firstOrNull{u->slots.none{it.uri==u}}
        slots=slots+CollageSlot(frame,unused);selected=slots.lastIndex;message=null
    }
    fun selectLayout(p:CollagePreset) {
        val photos=(slots.mapNotNull{it.uri}+pool).distinct()
        pool=photos.take(CollageGeometry.MAX_FRAMES)
        slots=p.frames.mapIndexed{i,f->CollageSlot(f,pool.getOrNull(i))}
        preset=p.name;custom=false;drawing=false;polygon=emptyList();selected=0;message=null
    }
    val request=PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val singlePicker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri->
        if(uri?.scheme=="content" && pickerIndex in slots.indices) {
            pool=(pool+uri).distinct().takeLast(CollageGeometry.MAX_FRAMES)
            updateSlot(pickerIndex){it.copy(uri=uri,zoom=1f,panX=0f,panY=0f)};message=null
        }
    }
    val bulkPicker=rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(CollageGeometry.MAX_FRAMES)){picked->
        val photos=picked.filter{it.scheme=="content"}.distinct()
        if(photos.isNotEmpty()) {
            pool=(slots.mapNotNull{it.uri}+photos+pool).distinct().take(CollageGeometry.MAX_FRAMES)
            if(custom && slots.isEmpty()) {
                message="Photos ready. Draw frames to fill them."
            } else {
                var p=0
                slots=slots.map{s->if(s.uri==null && p<photos.size)s.copy(uri=photos[p++]) else s}
                message=if(p<photos.size)"${photos.size-p} additional photos available for new frames." else null
            }
        }
    }
    fun export(action:suspend(Bitmap)->Unit) {
        if(busy || slots.isEmpty() || slots.any{it.uri==null})return
        val snapshot=slots.toList();busy=true;message=null
        scope.launch {
            try {
                val bitmap=withContext(Dispatchers.IO){renderCollage(context,snapshot,ratio,edge,gap,corners,bg)}
                try{action(bitmap)}finally{bitmap.recycle()}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){message="Export failed. Check each photo and available storage."}
            finally{busy=false}
        }
    }
    val documentPicker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(if(png)"image/png" else "image/jpeg")){uri->
        pendingLegacyExport=false
        if(uri!=null)export{bitmap->
            withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri)?.use{encodeCollage(bitmap,png,it)}?:throw IOException("Cannot write file")}
            message="Collage saved.";onSaved()
        }
    }
    val ready=slots.isNotEmpty() && slots.all{it.uri!=null} && !busy && !pendingLegacyExport
    val selectedSlot=slots.getOrNull(selected)
    val filled=slots.count{it.uri!=null}
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().padding(horizontal=12.dp,vertical=6.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            IconButton(onClick=onBack,enabled=!busy){Icon(Icons.AutoMirrored.Rounded.ArrowBack,"Back")}
            Text("Collage studio",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            Text("$filled/${slots.size}",style=MaterialTheme.typography.labelMedium)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            FilterChip(selected=!custom,onClick={if(custom)selectLayout(CollageGeometry.presets.first())},label={Text("Presets")},enabled=!busy)
            FilterChip(selected=custom,onClick={
                if(!custom){pool=(slots.mapNotNull{it.uri}+pool).distinct().take(CollageGeometry.MAX_FRAMES)
                    slots=emptyList();selected=0;custom=true;drawing=true;polygon=emptyList();preset="Custom"}
            },label={Text("Custom 16×16")},enabled=!busy)
            Spacer(Modifier.weight(1f))
            TextButton(onClick={bulkPicker.launch(request)},enabled=!busy){Text("Add photos")}
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
            val width=minOf(maxWidth,maxHeight*ratio);val height=width/ratio
            val accent=MaterialTheme.colorScheme.primary.toArgb()
            val touch=if(custom && drawing && shape!=CollageShape.POLYGON) {
                Modifier.pointerInput(shape,busy) {
                    fun point(p:Offset)=CollagePoint(CollageGeometry.snap(p.x/size.width),CollageGeometry.snap(p.y/size.height))
                    detectDragGestures(
                        onDragStart={if(!busy){dragStart=point(it);dragEnd=dragStart}},
                        onDragCancel={dragStart=null;dragEnd=null},
                        onDragEnd={
                            val a=dragStart;val b=dragEnd
                            if(a!=null && b!=null)CollageGeometry.drawnRect(a,b,shape)?.let{addFrame(it)}
                            dragStart=null;dragEnd=null
                        },
                        onDrag={change,_->if(!busy){change.consume();dragEnd=point(change.position)}},
                    )
                }
            }else Modifier.pointerInput(custom,drawing,shape,busy,slots.map{it.frame}) {
                detectTapGestures { p->
                    if(!busy) {
                        val x=p.x/size.width;val y=p.y/size.height
                        if(custom && drawing && shape==CollageShape.POLYGON) {
                            val vertex=CollagePoint(CollageGeometry.snap(x),CollageGeometry.snap(y))
                            if(polygon.size<32 && vertex !in polygon)polygon=polygon+vertex
                        } else {
                            val index=slots.indexOfLast{it.frame.contains(x,y)}
                            if(index>=0)selected=index
                        }
                    }
                }
            }
            Canvas(Modifier.width(width).height(height).testTag("collage_canvas").then(touch)){
                drawIntoCanvas{cc->
                    val c=cc.nativeCanvas;val w=size.width;val h=size.height
                    val canvasState=c.save();c.clipRect(0f,0f,w,h)
                    c.drawColor(bg)
                    slots.forEachIndexed{i,s->drawFrame(c,s,s.uri?.let{thumbnails[it]},w,h,gap*min(w,h),corners*min(w,h),bg,true,i,i==selected && !drawing)}
                    val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=accent;strokeWidth=1f;style=Paint.Style.STROKE}
                    if(custom && drawing) {
                        pen.alpha=92
                        for(i in 0..CollageGeometry.GRID){val x=w*i/CollageGeometry.GRID;val y=h*i/CollageGeometry.GRID
                            c.drawLine(x,0f,x,h,pen);c.drawLine(0f,y,w,y,pen)}
                        pen.alpha=255;pen.strokeWidth=3f
                        val a=dragStart;val b=dragEnd
                        if(a!=null&&b!=null)CollageGeometry.drawnRect(a,b,shape)?.let{c.drawPath(framePath(it,w,h,0f),pen)}
                        if(polygon.isNotEmpty()) {
                            val path=Path().apply{moveTo(polygon.first().x*w,polygon.first().y*h);polygon.drop(1).forEach{lineTo(it.x*w,it.y*h)}}
                            c.drawPath(path,pen);polygon.forEach{c.drawCircle(it.x*w,it.y*h,4f,pen)}
                        }
                    }
                    c.restoreToCount(canvasState)
                }
            }
            if(busy)CircularProgressIndicator()
        }
        Column(Modifier.fillMaxWidth().heightIn(max=276.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            if(!custom) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    CollageGeometry.presets.forEach{p->
                        Surface(onClick={selectLayout(p)},enabled=!busy,shape=MaterialTheme.shapes.small,
                            color=if(preset==p.name)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                            Column(Modifier.width(86.dp).padding(6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                Canvas(Modifier.size(52.dp)){
                                    drawIntoCanvas{c->p.frames.forEachIndexed{i,f->
                                        drawFrame(c.nativeCanvas,CollageSlot(f),null,size.width,size.height,2f,0f,NativeColor.BLACK,false,i,false)
                                        val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=0xff9c9bc0.toInt();style=Paint.Style.STROKE;strokeWidth=2f}
                                        c.nativeCanvas.drawPath(framePath(f,size.width,size.height,0f),pen)
                                    }}
                                }
                                Text(p.name,style=MaterialTheme.typography.labelSmall,maxLines=1)
                            }
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected=drawing,onClick={drawing=true},label={Text("Draw")},enabled=!busy)
                    FilterChip(selected=!drawing,onClick={drawing=false;polygon=emptyList()},label={Text("Assign")},enabled=!busy)
                    if(drawing)CollageShape.entries.forEach{s->FilterChip(selected=shape==s,onClick={shape=s;polygon=emptyList()},label={Text(s.title)},enabled=!busy)}
                }
                if(drawing) {
                    Text(if(shape==CollageShape.POLYGON)"Tap grid intersections to draw vertices, then finish the frame." else "Drag between grid intersections to draw a frame.",style=MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        if(shape==CollageShape.POLYGON)TextButton(onClick={
                            val f=CollageGeometry.polygon(polygon)
                            if(f==null)message="Draw a closed, non-crossing polygon with at least 3 vertices." else{addFrame(f);polygon=emptyList()}
                        },enabled=!busy&&polygon.size>=3){Text("Finish polygon")}
                        TextButton(onClick={if(polygon.isNotEmpty())polygon=polygon.dropLast(1) else if(slots.isNotEmpty()){slots=slots.dropLast(1);selected=slots.lastIndex.coerceAtLeast(0)}},enabled=!busy&&(polygon.isNotEmpty()||slots.isNotEmpty())){Text("Undo")}
                        TextButton(onClick={slots=emptyList();polygon=emptyList();selected=0},enabled=!busy){Text("Clear")}
                    }
                }
            }
            if(selectedSlot!=null && !drawing) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    slots.forEachIndexed{i,s->FilterChip(selected=selected==i,onClick={selected=i},
                        label={Text(if(s.uri==null)"${i+1} empty" else "${i+1}")},enabled=!busy)}
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text("Frame ${selected+1}",style=MaterialTheme.typography.labelMedium,modifier=Modifier.weight(1f))
                    TextButton(onClick={pickerIndex=selected;singlePicker.launch(request)},enabled=!busy){Text(if(selectedSlot.uri==null)"Choose photo" else "Replace")}
                    TextButton(onClick={updateSlot(selected){it.copy(fit=!it.fit,zoom=1f,panX=0f,panY=0f)}},enabled=!busy){Text(if(selectedSlot.fit)"Fit" else "Fill")}
                    if(custom)TextButton(onClick={slots=slots.filterIndexed{i,_->i!=selected};selected=selected.coerceAtMost(slots.lastIndex.coerceAtLeast(0))},enabled=!busy){Text("Remove")}
                }
                if(selectedSlot.uri!=null) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick={swapPhoto(selected-1)},enabled=!busy&&selected>0){Text("Swap previous")}
                        TextButton(onClick={swapPhoto(selected+1)},enabled=!busy&&selected<slots.lastIndex){Text("Swap next")}
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){Text("Zoom",Modifier.width(56.dp),style=MaterialTheme.typography.labelSmall);Slider(value=selectedSlot.zoom,onValueChange={v->updateSlot(selected){it.copy(zoom=v)}},valueRange=1f..3f,modifier=Modifier.weight(1f),enabled=!busy)}
                    Row(verticalAlignment=Alignment.CenterVertically){Text("Pan X",Modifier.width(56.dp),style=MaterialTheme.typography.labelSmall);Slider(value=selectedSlot.panX,onValueChange={v->updateSlot(selected){it.copy(panX=v)}},valueRange=-1f..1f,modifier=Modifier.weight(1f),enabled=!busy)}
                    Row(verticalAlignment=Alignment.CenterVertically){Text("Pan Y",Modifier.width(56.dp),style=MaterialTheme.typography.labelSmall);Slider(value=selectedSlot.panY,onValueChange={v->updateSlot(selected){it.copy(panY=v)}},valueRange=-1f..1f,modifier=Modifier.weight(1f),enabled=!busy)}
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                canvasRatios.forEach{(label,r)->FilterChip(selected=ratio==r,onClick={ratio=r},label={Text(label)},enabled=!busy)}
            }
            Row(verticalAlignment=Alignment.CenterVertically){Text("Spacing",Modifier.width(70.dp),style=MaterialTheme.typography.labelSmall);Slider(value=gap,onValueChange={gap=it},valueRange=0f..0.08f,modifier=Modifier.weight(1f),enabled=!busy)}
            Row(verticalAlignment=Alignment.CenterVertically){Text("Corners",Modifier.width(70.dp),style=MaterialTheme.typography.labelSmall);Slider(value=corners,onValueChange={corners=it},valueRange=0f..0.1f,modifier=Modifier.weight(1f),enabled=!busy)}
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                backgrounds.forEach{(label,c)->FilterChip(selected=bg==c,onClick={bg=c},label={Text(label)},enabled=!busy)}
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                listOf(1080,2048).forEach{r->FilterChip(selected=edge==r,onClick={edge=r},label={Text("$r px")},enabled=!busy)}
                FilterChip(selected=!png,onClick={png=false},label={Text("JPEG")},enabled=!busy)
                FilterChip(selected=png,onClick={png=true},label={Text("PNG")},enabled=!busy)
            }
        }
        message?.let { Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurface) }
        if(filled<slots.size)Text("Fill every frame before exporting.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick={
                if(Build.VERSION.SDK_INT<29){pendingLegacyExport=true;documentPicker.launch(collageName(png))}
                else export{bitmap->withContext(Dispatchers.IO){saveCollage(context,bitmap,png)};message="Saved to Pictures/Obsidian Collages.";onSaved()}
            },enabled=ready,modifier=Modifier.weight(1f).testTag("collage_save")){Text("Save collage")}
            Button(onClick={export{bitmap->
                val uri=withContext(Dispatchers.IO){shareCollage(context,bitmap,png)}
                val intent=Intent(Intent.ACTION_SEND).apply{type=if(png)"image/png" else "image/jpeg";putExtra(Intent.EXTRA_STREAM,uri);clipData=ClipData.newRawUri("Collage",uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)}
                context.startActivity(Intent.createChooser(intent,"Share collage"))
            }},enabled=ready,modifier=Modifier.weight(1f).testTag("collage_share")){Text("Share")}
        }
    }
}
