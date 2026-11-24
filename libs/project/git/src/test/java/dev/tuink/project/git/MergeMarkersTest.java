package dev.tuink.project.git;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class MergeMarkersTest {
    @Test void ordinaryDiff3AndCustomWidthKeepRealBlockBoundaries(){
        var lines=List.of("before","<<<<<<<<< HEAD","current","||||||||| base","ancestor","=========","incoming",">>>>>>>>> topic","after");
        var block=MergeMarkers.blocks(lines).get(0);assertEquals(1,block.start());assertEquals(8,block.end());
        assertEquals(List.of("current"),block.replacement(lines,MergeMarkers.Take.CURRENT));assertEquals(List.of("incoming"),block.replacement(lines,MergeMarkers.Take.INCOMING));assertEquals(List.of("current","incoming"),block.replacement(lines,MergeMarkers.Take.BOTH));
    }
    @Test void incompleteOrMismatchedMarkersAreNeverAnAutomaticTextReplacement(){
        assertTrue(MergeMarkers.blocks(List.of("<<<<<<< HEAD","current","=======","incoming")).isEmpty());
        assertTrue(MergeMarkers.blocks(List.of("<<<<<<< HEAD","current","========","incoming",">>>>>>> topic")).isEmpty());
        assertTrue(MergeMarkers.blocks(List.of("literal < symbols", "=== text")).isEmpty());
    }
    @Test void separateBlocksAndEmptySidesRemainIndependent(){
        var lines=List.of("<<<<<<< HEAD","=======","incoming",">>>>>>> topic","middle","<<<<<<< HEAD","current","=======",">>>>>>> topic");
        var blocks=MergeMarkers.blocks(lines);assertEquals(2,blocks.size());assertEquals(List.of(),blocks.get(0).replacement(lines,MergeMarkers.Take.CURRENT));assertEquals(List.of(),blocks.get(1).replacement(lines,MergeMarkers.Take.INCOMING));
    }
    @Test void markerCharactersInsideOrdinaryContentRemainPartOfTheChosenSide(){
        var current=List.of("current", "|||||||literal", "<<<<<<<literal", ">>>>>>>literal", "=======literal", "after");
        var incoming=List.of("incoming", "|||||||literal", ">>>>>>>literal", "after");
        var lines=new ArrayList<String>();lines.add("<<<<<<< HEAD");lines.addAll(current);lines.add("=======");lines.addAll(incoming);lines.add(">>>>>>> topic");
        var block=MergeMarkers.blocks(lines).get(0);
        assertEquals(current,block.replacement(lines,MergeMarkers.Take.CURRENT));
        assertEquals(incoming,block.replacement(lines,MergeMarkers.Take.INCOMING));
        var both=new ArrayList<>(current);both.addAll(incoming);assertEquals(both,block.replacement(lines,MergeMarkers.Take.BOTH));
    }
    @Test void duplicateOrOutOfOrderSectionsNeverAuthorizeAutomaticReplacement(){
        for(var body:List.of(
                List.of("current", "||||||| base", "base", "||||||| second base", "more base", "=======", "incoming"),
                List.of("current", "=======", "incoming", "=======", "more incoming"),
                List.of("current", "=======", "incoming", "||||||| late base"),
                List.of("current", "<<<<<<< nested", "nested current", "=======", "nested incoming", ">>>>>>> nested", "=======", "incoming"))){
            var lines=new ArrayList<String>();lines.add("<<<<<<< HEAD");lines.addAll(body);lines.add(">>>>>>> topic");
            assertTrue(MergeMarkers.blocks(lines).isEmpty(),lines.toString());
            lines.addAll(List.of("<<<<<<< HEAD", "next current", "=======", "next incoming", ">>>>>>> topic"));
            var blocks=MergeMarkers.blocks(lines);assertEquals(1,blocks.size());assertEquals(List.of("next current"),blocks.get(0).replacement(lines,MergeMarkers.Take.CURRENT));
        }
    }
    @Test void supportedNativeMarkerWidthsKeepMergeAndDiff3Sections(){
        for(int width:List.of(7,9,15))for(boolean diff3:List.of(false,true)){
            var lines=new ArrayList<String>();lines.add("<".repeat(width)+" HEAD");lines.add("current");
            if(diff3)lines.addAll(List.of("|".repeat(width)+" base","ancestor"));
            lines.addAll(List.of("=".repeat(width),"incoming",">".repeat(width)+" topic"));
            var block=MergeMarkers.blocks(lines).get(0);assertEquals(List.of("current"),block.replacement(lines,MergeMarkers.Take.CURRENT));assertEquals(List.of("incoming"),block.replacement(lines,MergeMarkers.Take.INCOMING));
        }
    }
    @Test void ordinaryShortComparisonLinesDoNotHideAFollowingConflict(){
        var lines=List.of("< ordinary text", "body", "<<<<<<< HEAD", "current", "=======", "incoming", ">>>>>>> topic");
        var blocks=MergeMarkers.blocks(lines);assertEquals(1,blocks.size());assertEquals(2,blocks.get(0).start());
        assertEquals(List.of("current"),blocks.get(0).replacement(lines,MergeMarkers.Take.CURRENT));
    }
}
