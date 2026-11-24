package dev.tuiframe.widget;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.*;
import dev.tuiframe.input.*;
import dev.tuiframe.style.CellStyle;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TextAreaTest {
    private final Rect bounds=new Rect(1,1,22,5);
    private final FocusContext focus=new FocusContext(true,true,FocusSpace.root(new Rect(0,0,30,10)));
    private InteractionResult<TextField.Action> input(TextArea area,TuiInputEvent event){return area.layout(bounds).handle(event,focus);}
    @Test void enterAndPasteRetainLinesAndGraphemeEditingCrossesLineBoundaries(){
        var area=new TextArea();input(area,new TextInput("A👩‍💻"));input(area,KeyStroke.of(KeyStroke.Key.ENTER));input(area,new PasteEvent("e\u0301中\r\nlast"));
        assertEquals("A👩‍💻\ne\u0301中\nlast",area.text());
        input(area,KeyStroke.of(KeyStroke.Key.HOME));input(area,KeyStroke.of(KeyStroke.Key.BACKSPACE));
        assertEquals("A👩‍💻\ne\u0301中last",area.text());
        input(area,KeyStroke.of(KeyStroke.Key.HOME));input(area,KeyStroke.of(KeyStroke.Key.DELETE));
        assertEquals("A👩‍💻\n中last",area.text());
    }
    @Test void verticalNavigationAndSelectionUseVisualColumnsAcrossUnequalLines(){
        var area=new TextArea();area.set("12345\n中x\n12345");area.buffer().selection(-1,4);
        input(area,KeyStroke.of(KeyStroke.Key.ARROW_DOWN,KeyStroke.Modifier.SHIFT));
        assertEquals("5\n中x",area.buffer().selectedText());
        input(area,KeyStroke.of(KeyStroke.Key.ARROW_DOWN,KeyStroke.Modifier.SHIFT));
        assertEquals(area.text().length()-1,area.buffer().cursor());
        assertEquals("5\n中x\n1234",area.buffer().selectedText());
    }
    @Test void selectAllAndReplaceWorkAcrossLinesAndTruncatedPasteDoesNothing(){
        var area=new TextArea();area.set("first\nsecond");input(area,KeyStroke.of(KeyStroke.Key.A,KeyStroke.Modifier.CTRL));
        assertEquals("first\nsecond",area.buffer().selectedText());
        assertEquals(TextField.Action.INPUT_REJECTED,input(area,new PasteEvent("bad",true)).output().orElseThrow());
        assertEquals("first\nsecond",area.text());input(area,new TextInput("replacement"));assertEquals("replacement",area.text());
    }
    @Test void doubleClickUsesTheCommonWordRulesAndCaptureCanBeCancelledBeforeRetirement(){
        var area=new TextArea();area.set("first\nword_42 last");area.buffer().selection(-1,0);
        input(area,new PointerEvent(2,4,PointerEvent.Kind.PRESS,PointerEvent.Button.LEFT,Set.of()));
        input(area,new PointerEvent(2,4,PointerEvent.Kind.RELEASE,PointerEvent.Button.LEFT,Set.of()));
        input(area,new PointerEvent(2,4,PointerEvent.Kind.PRESS,PointerEvent.Button.LEFT,Set.of()));
        assertEquals("word_42",area.buffer().selectedText());var p=area.layout(bounds);assertTrue(p.pointerCaptureActive());
        p.cancelPointerCapture(PointerCaptureCancellation.SURFACE_CHANGED);assertFalse(p.pointerCaptureActive());
        assertEquals("word_42",area.buffer().selectedText());
    }
    @Test void emptyOrClippedControlsDoNotEditAndScrollDoesNotRewriteTheCaret(){
        var area=new TextArea();area.set("a\nb\nc\nd\ne\nf\ng");area.buffer().selection(-1,0);
        assertFalse(area.layout(new Rect(0,0,0,0)).handle(KeyStroke.of(KeyStroke.Key.ENTER),focus).consumed());
        assertFalse(area.layout(new Rect(29,9,10,4)).handle(KeyStroke.of(KeyStroke.Key.ENTER),focus).consumed());
        input(area,new PointerEvent(2,2,PointerEvent.Kind.SCROLL_DOWN,PointerEvent.Button.NONE,Set.of()));
        assertEquals(0,area.buffer().cursor());assertTrue(area.layout(bounds).cursorPosition(focus).isEmpty());
        var cells=new CellBuffer(10,30);area.layout(bounds).paint(new Canvas(cells),role->CellStyle.DEFAULT,WidgetState.FOCUSED);
        assertEquals("c",cells.get(1,1).grapheme(), "Scroll clamps at the last complete viewport");
    }
}
