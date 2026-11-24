package dev.tuiframe.widget;

import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.*;
import dev.tuiframe.input.*;
import dev.tuiframe.scroll.*;
import dev.tuiframe.surface.*;
import dev.tuiframe.text.TerminalText;
import java.util.*;

/** Bounded form text using TextField editing, common text gestures, metrics and scrollbars. */
public final class TextArea implements InteractiveWidget<TextField.Action> {
    private final TextField buffer = new TextField();
    private final TextSurfacePointer<Integer> pointer = new TextSurfacePointer<>(Objects::equals);
    private String lastText;
    private Rect lastBounds;
    private int top, left, anchor = -1, preferred = -1, lastCaret = -1;
    public TextField buffer() { return buffer; }
    public String text() { return buffer.text(); }
    public boolean set(String text) { pointer.cancel(); return buffer.set(normalize(text)); }
    public boolean paste(String text) { pointer.cancel(); return buffer.insert(normalize(text)); }
    private static String normalize(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n')
            .codePoints().filter(cp -> cp == '\n' || cp == '\t' || !Character.isISOControl(cp))
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }
    @Override public Size measure(Size available) { return available; }
    @Override public Placement layout(Rect bounds) { return new Placement(bounds); }

    private final class Geometry implements TextSurfaceGeometry<Integer> {
        final List<String> lines = Arrays.asList(buffer.text().split("\n", -1));
        final int[] starts = new int[lines.size()];
        final List<TerminalText.Metrics> metrics = new ArrayList<>();
        final int columns;
        Geometry() {
            int start=0, max=1;
            for(int row=0;row<lines.size();row++) {
                starts[row]=start; start+=lines.get(row).length()+1;
                var m=TerminalText.metrics(lines.get(row),4); metrics.add(m); max=Math.max(max,m.visualWidth()+1);
            }
            columns=max;
        }
        public int totalRows(){return lines.size();}
        public int totalColumns(){return columns;}
        public int rowWidth(int row){return metrics.get(row).visualWidth();}
        public TextSurfaceInteraction.Visual visualPosition(Integer position) {
            int p=Math.max(0,Math.min(buffer.length(),position)), row=Arrays.binarySearch(starts,p);
            if(row<0) row=-row-2;
            return new TextSurfaceInteraction.Visual(row,metrics.get(row).visualColumnAt(p-starts[row]));
        }
        public Integer positionAt(TextSurfaceInteraction.Visual visual) {
            int row=Math.max(0,Math.min(lines.size()-1,visual.row()));
            return starts[row]+metrics.get(row).offsetForVisualColumn(Math.max(0,visual.column()),TerminalText.Bias.NEAREST);
        }
        public TextSurfaceInteraction.Visual normalize(TextSurfaceInteraction.Visual v){return visualPosition(positionAt(v));}
        public int previousColumn(int row,int col) {
            var m=metrics.get(row);return m.visualColumnAt(m.previousBoundary(m.offsetForVisualColumn(col,TerminalText.Bias.FLOOR)));
        }
        public int nextColumn(int row,int col) {
            var m=metrics.get(row);return m.visualColumnAt(m.nextBoundary(m.offsetForVisualColumn(col,TerminalText.Bias.CEIL)));
        }
    }
    public final class Placement implements PlacedPointerCapture<TextField.Action>, PlacedCursorSource {
        private final Rect bounds;
        private final Geometry geometry = new Geometry();
        private final ScrollLayout layout;
        private final TextSurfaceInteraction.Viewport viewport;
        private final Scrollbar vertical, horizontal;
        private final TextSurfacePointer.Placement<Integer> pointerPlacement;
        Placement(Rect bounds) {
            this.bounds=Objects.requireNonNull(bounds);
            layout=ScrollLayout.calculate(bounds,geometry.totalRows(),geometry.totalColumns(),0);
            var content=layout.contentBounds();
            var caret=geometry.visualPosition(buffer.cursor());
            boolean resized=lastBounds!=null&&!lastBounds.equals(bounds);
            if(resized)pointer.cancel();
            if(!content.isEmpty()&&(lastCaret!=buffer.cursor()||lastText!=buffer.text()||resized)) {
                top=caret.row()<top?caret.row():caret.row()>=top+content.height()?caret.row()-content.height()+1:top;
                left=caret.column()<left?caret.column():caret.column()>=left+content.width()?caret.column()-content.width()+1:left;
                lastCaret=buffer.cursor();lastText=buffer.text();lastBounds=bounds;
            }
            viewport=TextSurfaceInteraction.clamp(new TextSurfaceInteraction.Viewport(top,left,content.height(),content.width()),geometry.totalRows(),geometry.totalColumns());
            if(!content.isEmpty()){top=viewport.top();left=viewport.left();}
            vertical=layout.verticalScrollbarBounds()==null?null:Scrollbar.vertical(layout.verticalScrollbarBounds(),geometry.totalRows(),top);
            horizontal=layout.horizontalScrollbarBounds()==null?null:Scrollbar.horizontal(layout.horizontalScrollbarBounds(),geometry.totalColumns(),left);
            pointerPlacement=new TextSurfacePointer.Placement<>(bounds,layout,vertical,horizontal,geometry,viewport,
                geometry.totalRows(),geometry.totalColumns(),TextSurfacePointer.Policy.source(false));
        }
        @Override public Rect bounds(){return bounds;}
        @Override public boolean pointerCaptureActive(){return pointer.capturing();}
        @Override public InteractionResult<TextField.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            pointer.cancel();anchor=-1;return InteractionResult.<TextField.Action>handled().withPointerCapture(PointerCaptureRequest.RELEASE);
        }
        @Override public Optional<Point> cursorPosition(FocusContext context) {
            if(!context.focused()||!context.enabled()||!InteractionVisibility.FULL_BOUNDS.allows(bounds,context.space().parentClip())) return Optional.empty();
            var c=geometry.visualPosition(buffer.cursor());var b=layout.contentBounds();
            var p=new Point(b.x()+c.column()-left,b.y()+c.row()-top);
            return b.contains(p)?Optional.of(p):Optional.empty();
        }
        @Override public void paint(Canvas canvas,Theme theme,WidgetState state) {
            var style=ControlStyles.input(theme,state);int mark=canvas.save();
            try {
                if(!canvas.clip(bounds))return;canvas.fill(bounds,style);var b=layout.contentBounds();
                for(int r=0;r<b.height()&&top+r<geometry.totalRows();r++) {
                    int row=top+r;var m=geometry.metrics.get(row);
                    String visible=CellText.clipIndexed(m,left,b.width());
                    CellText.draw(canvas,b.x(),b.y()+r,visible,style);
                    int from=Math.max(0,buffer.selectionStart()-geometry.starts[row]);
                    int to=Math.min(geometry.lines.get(row).length(),buffer.selectionEnd()-geometry.starts[row]);
                    if(state.enabled()&&buffer.hasSelection()&&to>from) {
                        int x1=Math.max(0,m.visualColumnAt(from)-left),x2=Math.min(b.width(),m.visualColumnAt(to)-left);
                        if(x2>x1) {
                            int selectionMark=canvas.save();
                            if(canvas.clip(new Rect(b.x()+x1,b.y()+r,x2-x1,1))) {
                                var selected=theme.resolveStyle(WidgetThemeKeys.TEXT_FIELD_SELECTION,style.inverted().emphasis(style.bold(),true));
                                canvas.fill(b,selected);CellText.draw(canvas,b.x(),b.y()+r,visible,selected);
                            }canvas.restore(selectionMark);
                        }
                    }
                }
                var scrollStyle=ScrollStyle.fromParent(style,style);
                if(vertical!=null)vertical.draw(canvas,scrollStyle);if(horizontal!=null)horizontal.draw(canvas,scrollStyle);
                layout.paintCorner(canvas,scrollStyle);
            } finally {canvas.restore(mark);}
        }
        @Override public InteractionResult<TextField.Action> handle(TuiInputEvent event,FocusContext context) {
            if(!context.enabled()||!InteractionVisibility.FULL_BOUNDS.allows(bounds,context.space().parentClip())){pointer.cancel();return InteractionResult.ignored();}
            if(event instanceof PointerEvent mouse) {
                var result=pointer.handle(pointerPlacement,mouse,mouse.modifiers().contains(KeyStroke.Modifier.SHIFT),System.nanoTime());
                if(!result.consumed())return InteractionResult.ignored();
                top=result.viewport().top();left=result.viewport().left();
                if(result.target()!=null) {
                    int target=result.target();
                    if(result.action()==TextSurfacePointer.Action.WORD) {
                        var range=TerminalText.wordAt(TerminalText.metrics(buffer.text(),4),target);
                        buffer.selection(range.start(),range.end());anchor=range.start();
                    } else {
                        if(result.action()==TextSurfacePointer.Action.BEGIN)anchor=target;
                        else if(anchor<0)anchor=buffer.hasSelection()?(buffer.cursor()==buffer.selectionStart()?buffer.selectionEnd():buffer.selectionStart()):buffer.cursor();
                        buffer.selection(anchor,target);
                    }
                    lastCaret=buffer.cursor();
                }
                return InteractionResult.<TextField.Action>focus(FocusRequest.SELF).withPointerCapture(pointer.capturing()?PointerCaptureRequest.ACQUIRE:PointerCaptureRequest.RELEASE);
            }
            pointer.cancel();if(!context.focused())return InteractionResult.ignored();
            String before=buffer.text();
            if(event instanceof PasteEvent paste) {
                if(paste.truncated()||!TextArea.this.paste(paste.text()))return InteractionResult.output(TextField.Action.INPUT_REJECTED);
            } else if(event instanceof KeyStroke key && !key.has(KeyStroke.Modifier.ALT)&&!key.has(KeyStroke.Modifier.SUPER)) {
                if(key.key()==KeyStroke.Key.ENTER&&!key.has(KeyStroke.Modifier.CTRL))buffer.insert("\n");
                else if(switch(key.key()){case ARROW_UP,ARROW_DOWN,PAGE_UP,PAGE_DOWN,HOME,END->true;default->false;}) {
                    var move=switch(key.key()) {
                        case ARROW_UP->TextSurfaceInteraction.Move.UP;case ARROW_DOWN->TextSurfaceInteraction.Move.DOWN;
                        case PAGE_UP->TextSurfaceInteraction.Move.PAGE_UP;case PAGE_DOWN->TextSurfaceInteraction.Move.PAGE_DOWN;
                        case HOME->key.has(KeyStroke.Modifier.CTRL)?TextSurfaceInteraction.Move.START:TextSurfaceInteraction.Move.HOME;
                        default->key.has(KeyStroke.Modifier.CTRL)?TextSurfaceInteraction.Move.DOCUMENT_END:TextSurfaceInteraction.Move.END;
                    };
                    var moved=TextSurfaceInteraction.move(geometry,geometry.visualPosition(buffer.cursor()),move,viewport.rows(),preferred);preferred=moved.preferredColumn();
                    int a=key.has(KeyStroke.Modifier.SHIFT)?buffer.hasSelection()?(buffer.cursor()==buffer.selectionStart()?buffer.selectionEnd():buffer.selectionStart()):buffer.cursor():-1;
                    buffer.selection(a,geometry.positionAt(moved.visual()));
                } else {preferred=-1;return buffer.layout(new Rect(bounds.x(),bounds.y(),bounds.width(),Math.min(1,bounds.height()))).handle(event,context);}
            } else {preferred=-1;return buffer.layout(new Rect(bounds.x(),bounds.y(),bounds.width(),Math.min(1,bounds.height()))).handle(event,context);}
            if(!before.equals(buffer.text()))preferred=-1;
            return before.equals(buffer.text())?InteractionResult.handled():InteractionResult.output(TextField.Action.VALUE_CHANGED);
        }
    }
}
