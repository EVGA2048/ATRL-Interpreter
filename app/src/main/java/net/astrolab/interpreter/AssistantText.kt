package net.astrolab.interpreter

/** Small, deliberately bounded Markdown subset for private assistant messages.
 * Unrecognized markup stays literal; no HTML execution or automatic link opening.
 */
internal enum class ReplyBlockKind { PARAGRAPH, HEADING, BULLET, NUMBERED, QUOTE, CODE, RULE }
internal data class ReplyBlock(val kind:ReplyBlockKind,val text:String,val detail:String="")
internal data class ReplySpan(val text:String,val bold:Boolean=false,val italic:Boolean=false,val code:Boolean=false)
internal fun replyBlocks(input:String):List<ReplyBlock>{
    val lines=input.take(12000).replace("\r\n","\n").split('\n')
    val result=mutableListOf<ReplyBlock>()
    val paragraph=mutableListOf<String>()
    fun flush(){if(paragraph.isNotEmpty()){result+=ReplyBlock(ReplyBlockKind.PARAGRAPH,paragraph.joinToString("\n"));paragraph.clear()}}
    val heading=Regex("^(#{1,6}) +(.+)$")
    val bullet=Regex("^\\s*[-+*] +(.+)$")
    val numbered=Regex("^\\s*(\\d{1,6}[.)]) +(.+)$")
    var i=0
    while(i<lines.size){
        val line=lines[i];val trim=line.trim()
        if(trim.startsWith("```")){
            flush();val lang=trim.removePrefix("```").trim().take(32);val code=mutableListOf<String>();i++
            while(i<lines.size&&!lines[i].trim().startsWith("```")){code+=lines[i];i++}
            result+=ReplyBlock(ReplyBlockKind.CODE,code.joinToString("\n"),lang);i++;continue
        }
        val h=heading.matchEntire(trim);val n=numbered.matchEntire(line);val b=bullet.matchEntire(line)
        when{
            trim.isEmpty()->flush()
            h!=null->{flush();result+=ReplyBlock(ReplyBlockKind.HEADING,h.groupValues[2],h.groupValues[1].length.toString())}
            trim=="---"||trim=="***"||trim=="___"->{flush();result+=ReplyBlock(ReplyBlockKind.RULE,"")}
            n!=null->{flush();result+=ReplyBlock(ReplyBlockKind.NUMBERED,n.groupValues[2],n.groupValues[1])}
            b!=null->{flush();result+=ReplyBlock(ReplyBlockKind.BULLET,b.groupValues[1])}
            trim.startsWith("> ")->{flush();result+=ReplyBlock(ReplyBlockKind.QUOTE,trim.removePrefix("> "))}
            else->paragraph+=line
        }
        i++
    }
    flush()
    return result
}
internal fun replySpans(input:String):List<ReplySpan>{
    val result=mutableListOf<ReplySpan>();val plain=StringBuilder()
    fun flush(){if(plain.isNotEmpty()){result+=ReplySpan(plain.toString());plain.clear()}}
    var i=0
    while(i<input.length){
        val marker=when{
            input.startsWith("**",i)->"**"
            input.startsWith("__",i)->"__"
            input[i]=='`'->"`"
            input[i]=='*'->"*"
            else->null
        }
        if(marker!=null){
            val end=input.indexOf(marker,i+marker.length)
            if(end>i+marker.length&&!input.substring(i+marker.length,end).contains('\n')){
                flush();result+=ReplySpan(input.substring(i+marker.length,end),bold=marker.length==2,italic=marker=="*",code=marker=="`")
                i=end+marker.length;continue
            }
            plain.append(marker);i+=marker.length;continue
        }
        plain.append(input[i++])
    }
    flush();return result
}
