package com.obsidianlens.feature.editor

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as NativeCanvas
import android.graphics.Color as NativeColor
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun privacyTexture(source:Bitmap,edge:Int):Bitmap {
    val factor=min(1f,edge.toFloat()/max(source.width,source.height))
    return Bitmap.createScaledBitmap(source,(source.width*factor).roundToInt().coerceAtLeast(1),
        (source.height*factor).roundToInt().coerceAtLeast(1),true)
}
private fun drawPrivacy(canvas:NativeCanvas,source:Bitmap,pixel:Bitmap,soft:Bitmap,marks:List<PrivacyMark>,w:Float,h:Float) {
    val save=canvas.save();canvas.clipRect(0f,0f,w,h)
    canvas.drawBitmap(source,null,RectF(0f,0f,w,h),Paint(Paint.FILTER_BITMAP_FLAG))
    // Always put opaque marks over cosmetic effects, even if drawn first. A later blur must
    // never reveal the original pixels beneath an already-covered region.
    for(mark in PrivacyGeometry.renderOrder(marks)) {
        if(mark.points.isEmpty())continue
        val solid=mark.mode.opaque
        val paint=Paint().apply{
            isAntiAlias=!solid
            color=if(mark.mode==PrivacyMode.WHITE)NativeColor.WHITE else NativeColor.BLACK
            strokeWidth=mark.size*min(w,h)
            strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
            if(!solid) {
                val tex=if(mark.mode==PrivacyMode.PIXEL)pixel else soft
                isFilterBitmap=mark.mode==PrivacyMode.SOFT
                shader=BitmapShader(tex,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP).apply{
                    setLocalMatrix(Matrix().apply{setScale(w/tex.width,h/tex.height)})
                }
            }
        }
        val first=mark.points.first();val last=mark.points.last()
        if(mark.rectangle) {
            val x1=min(first.x,last.x)*w;val x2=max(first.x,last.x)*w
            val y1=min(first.y,last.y)*h;val y2=max(first.y,last.y)*h
            if(x2-x1<1f || y2-y1<1f)continue
            paint.style=Paint.Style.FILL;canvas.drawRect(x1,y1,x2,y2,paint)
        } else if(mark.points.size==1) {
            paint.style=Paint.Style.FILL
            canvas.drawCircle(first.x*w,first.y*h,paint.strokeWidth/2,paint)
        } else {
            val path=Path().apply{moveTo(first.x*w,first.y*h);mark.points.drop(1).forEach{lineTo(it.x*w,it.y*h)}}
            paint.style=Paint.Style.STROKE;canvas.drawPath(path,paint)
        }
    }
    canvas.restoreToCount(save)
}
private fun renderPrivacy(source:Bitmap,marks:List<PrivacyMark>):Bitmap {
    require(marks.isNotEmpty() && marks.all(PrivacyGeometry::valid))
    val out=Bitmap.createBitmap(source.width,source.height,Bitmap.Config.ARGB_8888)
    val pixel=privacyTexture(source,40);val soft=privacyTexture(source,22)
    try{drawPrivacy(NativeCanvas(out),source,pixel,soft,marks,source.width.toFloat(),source.height.toFloat());return out}
    catch(e:Exception){out.recycle();throw e}
    finally{if(pixel!==source)pixel.recycle();if(soft!==source && soft!==pixel)soft.recycle()}
}

@Composable
fun PrivacyBrushScreen(sourceUri:Uri,onBack:()->Unit,onSaved:()->Unit) {
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    var source by remember(sourceUri){mutableStateOf<Bitmap?>(null)}
    var loading by remember(sourceUri){mutableStateOf(true)}
    var mode by remember{mutableStateOf(PrivacyMode.SOLID)}
    var rectangle by remember{mutableStateOf(false)}
    var brushSize by remember{mutableFloatStateOf(.10f)}
    var marks by remember(sourceUri){mutableStateOf<List<PrivacyMark>>(emptyList())}
    var active by remember{mutableStateOf<PrivacyMark?>(null)}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(sourceUri){
        try{source=withContext(Dispatchers.IO){decodeLocalPhoto(context,sourceUri)}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){message="This photo could not be opened."}
        finally{loading=false}
    }
    val previewSource=source
    val pixel=remember(previewSource){previewSource?.let{privacyTexture(it,40)}}
    val soft=remember(previewSource){previewSource?.let{privacyTexture(it,22)}}
    fun export(action:suspend(Bitmap)->Unit){
        val bitmap=source?:return
        if(busy||marks.isEmpty())return
        val snapshot=marks.toList();busy=true;message=null
        scope.launch{
            try{
                val result=withContext(Dispatchers.Default){renderPrivacy(bitmap,snapshot)}
                try{action(result)}finally{result.recycle()}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){message="Export failed. Check storage and try again."}
            finally{busy=false}
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")){uri->
        if(uri!=null)export{bitmap->
            withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri)?.use{writeToolPng(bitmap,it)}?:throw IOException("Cannot write")}
            message="Redacted copy saved.";onSaved()
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().padding(horizontal=12.dp,vertical=6.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick=onBack,enabled=!busy){Icon(Icons.AutoMirrored.Rounded.ArrowBack,"Back")}
            Text("Privacy brush",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            Text("OFFLINE",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
        }
        Text("Cover confidential details completely. Solid blackout or whiteout permanently replaces pixels in the exported copy.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
            val bitmap=previewSource
            if(loading||busy)CircularProgressIndicator()
            else if(bitmap==null||pixel==null||soft==null)Text("No photo available")
            else{
                val ratio=bitmap.width.toFloat()/bitmap.height
                val w=minOf(maxWidth,maxHeight*ratio);val h=w/ratio
                Canvas(Modifier.width(w).height(h).testTag("privacy_canvas")
                    .pointerInput(sourceUri,mode,rectangle,brushSize,busy){
                        fun norm(p:Offset)=StickerPoint((p.x/this.size.width).coerceIn(0f,1f),(p.y/this.size.height).coerceIn(0f,1f))
                        detectDragGestures(
                            onDragStart={if(!busy){active=PrivacyMark(mode,listOf(norm(it)),brushSize,rectangle);message=null}},
                            onDragCancel={active=null},
                            onDragEnd={active?.let{if(PrivacyGeometry.valid(it))marks=marks+it};active=null},
                            onDrag={change,_->change.consume();active?.let{mark->
                                val p=norm(change.position)
                                active=mark.copy(points=if(mark.rectangle)listOf(mark.points.first(),p) else if(mark.points.size<4096)mark.points+p else mark.points)
                            }},
                        )
                    }.pointerInput(sourceUri,mode,rectangle,brushSize,busy){
                        detectTapGestures{p->if(!busy&&!rectangle)marks=marks+PrivacyMark(mode,
                            listOf(StickerPoint((p.x/this.size.width).coerceIn(0f,1f),(p.y/this.size.height).coerceIn(0f,1f))),brushSize,false)}
                    }){
                    drawIntoCanvas{c->drawPrivacy(c.nativeCanvas,bitmap,pixel,soft,marks+listOfNotNull(active),this.size.width,this.size.height)}
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            PrivacyMode.entries.forEach{m->FilterChip(selected=mode==m,onClick={mode=m},label={Text(m.title)},enabled=!busy)}
        }
        if(!mode.opaque || marks.any{!it.mode.opaque})Text("Pixelation and soft blur are cosmetic, not reliable redaction. Use an opaque mark for sensitive information.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)){
            FilterChip(selected=!rectangle,onClick={rectangle=false},label={Text("Brush")},enabled=!busy)
            FilterChip(selected=rectangle,onClick={rectangle=true},label={Text("Box")},enabled=!busy)
            Spacer(Modifier.weight(1f))
            TextButton(onClick={marks=marks.dropLast(1)},enabled=!busy&&marks.isNotEmpty()){Text("Undo")}
            TextButton(onClick={marks=emptyList()},enabled=!busy&&marks.isNotEmpty()){Text("Clear")}
        }
        if(!rectangle)Row(verticalAlignment=Alignment.CenterVertically){
            Text("Brush size",style=MaterialTheme.typography.labelMedium)
            Slider(value=brushSize,onValueChange={brushSize=it},valueRange=.025f..0.35f,modifier=Modifier.weight(1f),enabled=!busy)
        }
        message?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick={
                if(Build.VERSION.SDK_INT<29)picker.launch(toolOutputName("Redacted","png"))
                else export{bitmap->withContext(Dispatchers.IO){saveToolImage(context,bitmap,toolOutputName("Redacted","png"),"Obsidian Redacted")};message="Redacted copy saved.";onSaved()}
            },enabled=!busy&&marks.isNotEmpty()&&source!=null,modifier=Modifier.weight(1f)){Text("Save copy")}
            Button(onClick={export{bitmap->
                val uri=withContext(Dispatchers.IO){stageToolShare(context,toolOutputName("Redacted","png")){writeToolPng(bitmap,it)}}
                shareToolOutput(context,uri,"image/png","Share redacted copy")
            }},enabled=!busy&&marks.isNotEmpty()&&source!=null,modifier=Modifier.weight(1f)){Text("Share")}
        }
    }
}
