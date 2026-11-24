package dev.tuink.project.git;

import java.util.*;

/** Git marker recognition; editing and Undo belong to the caller's ordinary document engine. */
public final class MergeMarkers {
    private MergeMarkers() {}
    public enum Take { CURRENT, INCOMING, BOTH }
    public record Block(int start,int end,int currentStart,int currentEnd,int incomingStart,int incomingEnd) {
        public List<String> replacement(List<String> lines,Take side){
            var result=new ArrayList<String>();
            if(side==Take.CURRENT||side==Take.BOTH)result.addAll(lines.subList(currentStart,currentEnd));
            if(side==Take.INCOMING||side==Take.BOTH)result.addAll(lines.subList(incomingStart,incomingEnd));
            return List.copyOf(result);
        }
    }
    public static List<Block> blocks(List<String> lines){
        var result=new ArrayList<Block>();
        int start=-1,width=0,base=-1,middle=-1,nested=0;
        boolean invalid=false;
        for(int i=0;i<lines.size();i++){
            String line=lines.get(i);
            if(start<0){
                width=labelledWidth(line,'<');if(width<7)continue;
                start=i;base=middle=-1;nested=0;invalid=false;continue;
            }
            // Ambiguous or malformed sections require manual editing. Never rescan an
            // inner marker as a standalone block inside an unresolved outer conflict.
            if(labelledWidth(line,'<')==width){nested++;invalid=true;continue;}
            if(labelledWidth(line,'>')==width){
                if(nested>0){nested--;continue;}
                if(!invalid&&middle>=0)result.add(new Block(start,i+1,start+1,base<0?middle:base,middle+1,i));
                start=-1;continue;
            }
            if(nested>0)continue;
            if(labelledWidth(line,'|')==width){
                if(base>=0||middle>=0)invalid=true;else base=i;
            }else if(run(line,'=')==width&&line.length()==width){
                if(middle>=0)invalid=true;else middle=i;
            }
        }
        return List.copyOf(result);
    }
    private static int labelledWidth(String text,char ch){
        int width=run(text,ch);
        return width>0&&(text.length()==width||text.charAt(width)==' ')?width:0;
    }
    private static int run(String text,char ch){int i=0;while(i<text.length()&&text.charAt(i)==ch)i++;return i;}
}
