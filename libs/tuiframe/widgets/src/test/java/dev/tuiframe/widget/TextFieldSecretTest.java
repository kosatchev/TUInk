package dev.tuiframe.widget;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.style.CellStyle;
import org.junit.jupiter.api.Test;

class TextFieldSecretTest {
    @Test void paintAndSelectionNeverExportTheSecretIncludingWideAndSelectedCells(){
        String secret="token-漢字-👩‍💻-private";var field=new TextField().secret(true);field.set(secret);field.selectAll();assertEquals("",field.selectedText());
        var cells=new CellBuffer(1,50);field.layout(new Rect(0,0,50,1)).paint(new Canvas(cells),key->CellStyle.DEFAULT,WidgetState.FOCUSED);
        var visible=new StringBuilder();for(int x=0;x<50;x++)visible.append(cells.get(0,x).grapheme());assertFalse(visible.toString().contains("token"));assertFalse(visible.toString().contains("private"));assertFalse(visible.toString().contains("漢"));assertTrue(visible.toString().contains("•"));assertEquals(secret,field.text());
        field.secret(false);assertEquals(secret,field.selectedText());
    }
}
