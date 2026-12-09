package net.astrolab.interpreter

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable internal fun AssistantReplyText(value:String,onCopy:(String)->Unit){
    val scheme=MaterialTheme.colorScheme
    val blocks=remember(value){replyBlocks(value)}
    SelectionContainer{
        Column(verticalArrangement=Arrangement.spacedBy(9.dp)){
            for(block in blocks){
                val annotated=remember(block,scheme.primary,scheme.surfaceVariant){
                    buildAnnotatedString{
                        for(span in replySpans(block.text)){
                            withStyle(SpanStyle(fontWeight=if(span.bold)FontWeight.SemiBold else null,
                                fontStyle=if(span.italic)FontStyle.Italic else null,
                                fontFamily=if(span.code)FontFamily.Monospace else null,
                                background=if(span.code)scheme.surfaceVariant else androidx.compose.ui.graphics.Color.Unspecified)){
                                append(span.text)
                            }
                        }
                    }
                }
                when(block.kind){
                    ReplyBlockKind.HEADING->Text(annotated,fontSize=if(block.detail.toIntOrNull() in 1..2)19.sp else 17.sp,
                        lineHeight=26.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.padding(top=5.dp))
                    ReplyBlockKind.BULLET,ReplyBlockKind.NUMBERED->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp)){
                        Text(if(block.kind==ReplyBlockKind.BULLET)"•" else block.detail,fontSize=16.sp,lineHeight=25.sp,color=scheme.onSurfaceVariant)
                        Text(annotated,fontSize=16.sp,lineHeight=25.sp,modifier=Modifier.weight(1f))
                    }
                    ReplyBlockKind.QUOTE->Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        Box(Modifier.width(2.dp).fillMaxHeight().background(scheme.outline))
                        Text(annotated,fontSize=15.sp,lineHeight=24.sp,color=scheme.onSurfaceVariant)
                    }
                    ReplyBlockKind.CODE->Surface(shape=RoundedCornerShape(12.dp),color=scheme.surfaceVariant,modifier=Modifier.fillMaxWidth()){
                        Column{
                            Row(Modifier.fillMaxWidth().padding(start=12.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
                                Text(block.detail.ifBlank{"代码"},fontSize=12.sp,color=scheme.onSurfaceVariant,modifier=Modifier.weight(1f))
                                TextButton(onClick={onCopy(block.text)}){Text("复制",fontSize=12.sp)}
                            }
                            HorizontalDivider(color=scheme.outline.copy(alpha=.5f))
                            Text(block.text,fontFamily=FontFamily.Monospace,fontSize=13.sp,lineHeight=20.sp,
                                modifier=Modifier.horizontalScroll(rememberScrollState()).padding(12.dp))
                        }
                    }
                    ReplyBlockKind.RULE->HorizontalDivider(color=scheme.outline.copy(alpha=.5f))
                    ReplyBlockKind.PARAGRAPH->Text(annotated,fontSize=16.sp,lineHeight=25.sp)
                }
            }
        }
    }
}
