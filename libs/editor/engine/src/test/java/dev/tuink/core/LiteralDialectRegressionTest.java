package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.format.*;
import dev.tuink.editor.language.*;
import dev.tuink.language.LanguageModules;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;

/** Fixed programs and independent parsers detect literal changes even when both lexer passes agree. */
class LiteralDialectRegressionTest {
    @org.junit.jupiter.api.io.TempDir Path directory;
    private static final List<DocumentFormatSpec> MODES=List.of(
        new DocumentFormatSpec(null,LineEndingPolicy.KEEP,IndentationPolicy.SPACES,4,2),
        new DocumentFormatSpec(null,LineEndingPolicy.KEEP,IndentationPolicy.SPACES,2,4),
        new DocumentFormatSpec(null,LineEndingPolicy.KEEP,IndentationPolicy.TABS,0,0,IndentationAction.KEEP_COLUMNS,4));
    private static List<String> lines(String text){return List.of(text.split("\n",-1));}
    private static List<String> convert(String file,String text,DocumentFormatSpec mode)throws Exception {
        try{return IndentationActionsTest.apply(file,lines(text),mode);}
        catch(IOException failure){throw new IOException(file+" · "+mode.indentationAction()+" · "+failure.getMessage(),failure);}
    }
    private static void refused(String file,String text)throws Exception {
        for(var mode:MODES)assertThrows(IOException.class,()->convert(file,text,mode),file+"\n"+text);
        if(LanguageModules.forFileName(file).indentationCapabilities().autoformat())
            assertThrows(IOException.class,()->convert(file,text,DocumentFormatSpec.autoIndentation()),file+"\n"+text);
    }
    @Test void javaUnicodeSyntaxCannotHideLiteralOrCommentBoundaries()throws Exception {
        String u="\\"+"u";
        String source="class Text {\n    String value = "+(u+"0022").repeat(3)+"\n        literal\n"+(u+"0022").repeat(3)+";\n}\n";
        refused("Text.java",source);
        for(String escape:List.of("000a","000d","0022","0027","002f","005c","007b","uu0022"))
            refused("Text.java","class Text {\n    // "+u+escape+"\n    String value = \"data\";\n}\n");
        for(String value:List.of(u+"0061",u+"03a9","\\"+u+"0022")) {
            String ordinary="class Text {\n    String value = \""+value+"\";\n}\n";
            for(var mode:MODES)assertTrue(String.join("\n",convert("Text.java",ordinary,mode)).contains("\""+value+"\""));
        }
    }
    @Test void sqlDialectAmbiguitiesRefuseInsteadOfInventingStringBoundaries()throws Exception {
        refused("query.sql","SELECT '\\' AS a;\nSELECT '\n    literal\n' AS b; -- '\n");
        for(String opening:List.of("--'","/* outer /* inner */","/*! SELECT '","SELECT # '"))
            refused("query.sql",opening+"\nSELECT '\n    literal\n';\n");
        String longTag="$"+"tag".repeat(50)+"$";
        refused("query.sql","SELECT "+longTag+"\n    literal\n"+longTag+";\n");
    }
    @Test void knownSqlLiteralFamiliesKeepTheirCompleteRawBodies()throws Exception {
        for(String delimiter:List.of("'","\"","$$","$tag$","$тег$","$a\u0301$")) {
            String text="    SELECT "+delimiter+"\n    literal \\ path\n"+delimiter+";\n";
            for(var mode:MODES)assertEquals("    literal \\ path",convert("query.sql",text,mode).get(1));
        }
        String escaped="    SELECT E'first\\'\n    literal\n';\n";
        for(var mode:MODES)assertEquals("    literal",convert("query.sql",escaped,mode).get(1));
        String names="    SELECT identifier$tag$;\n    SELECT 'first\n    literal\n';\n";
        for(var mode:MODES)assertEquals("    literal",convert("query.sql",names,mode).get(2));
    }
    @Test void cTranslationPhasesCannotTurnCommentTextIntoEditableLiteralData()throws Exception {
        for(String continuation:List.of("\\","\\ \t","??/")) {
            String text="#include <cstdio>\nint main() {\n    // comment "+continuation+"\n"
                +"    R\"(fake\n    const char *s = R\"tag(first )\"\n    literal\n)tag\"; // \"\n"
                +"    std::printf(\"%s\",s);\n}\n";
            refused("f.cpp",text);refused("f.c",text);
        }
        refused("f.cpp","int f() {\n    /\\\n* comment */ return 1;\n}\n");
        String macro="#define VALUE (1 + \\\n    2)\nint f() {\n    return VALUE;\n}\n";
        for(var mode:MODES)assertFalse(convert("f.c",macro,mode).isEmpty());
        String raw="void f() {\n    auto s = R\"tag(first \"\n    literal\n)tag\"; // \"\n    (void)s;\n}\n";
        for(var mode:MODES)assertEquals("    literal",convert("f.cpp",raw,mode).get(2));
        refused("f.h",raw);refused("f.ino",raw);
        String afterRaw="#include <cstdio>\nint main() {\n    auto ignored = R\"tag(first\n)tag\"; // ??/\n"
            +"    R\"(fake\n    const char *s = R\"tag(first )\"\n    literal\n)tag\"; // \"\n"
            +"    std::printf(\"%s\",s);\n}\n";
        refused("f.cpp",afterRaw);
    }
    @Test void bashCommentsEscapedTokensAndAnsiQuotesPreserveExecutedValues()throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(Path.of("/bin/bash")));
        var starts=List.of("printf hi;# '","printf %s \\'","printf %s \\$'\\'","printf %s 'x';# <<EOF \"",
            "printf %s foo\\\n#'ignored'","printf %s foo\\ #comment","printf %s foo\u2003#'quoted'");
        for(String start:starts) {
            String text=start+"\nx='\n    literal\n' # '\nprintf '%s' \"$x\"\n";
            String expected=run(List.of("/bin/bash","-c",text),"");
            for(var mode:MODES)assertEquals(expected,run(List.of("/bin/bash","-c",String.join("\n",convert("f.sh",text,mode))),""),start);
        }
        String ansi="f() {\n    x=$'first\\'\n    literal <<EOF\nlast'\n    printf '%s' \"$x\"\n}\nf\n";
        for(var mode:MODES)assertEquals(run(List.of("/bin/bash","-c",ansi),""),run(List.of("/bin/bash","-c",String.join("\n",convert("f.sh",ansi,mode))),""));
    }
    @Test void tomlQuoteRunsCannotExposeTheNextMultilineValue()throws Exception {
        requirePython();
        boolean available=python("import importlib.util; print(importlib.util.find_spec('tomllib') is not None)","").strip().equals("True");
        if(Boolean.getBoolean("tuink.requirePythonOracle"))assertTrue(available,"The semantic corpus requires Python with tomllib");
        else Assumptions.assumeTrue(available,"Python 3.11+ provides the independent TOML parser");
        int accepted=0;
        for(String quote:List.of("'","\""))for(int count:List.of(3,4,5))for(String comment:List.of("",quote,quote+" "+quote.repeat(3))) {
            String d=quote.repeat(3);
            String text="a = "+d+"first"+quote.repeat(count)+" # "+comment+"\nb = "+d+"\n    literal\n"+d+" # "+d+"\n";
            String expected=python("import tomllib,json,sys; print(json.dumps(tomllib.loads(sys.stdin.read()),sort_keys=True))",text);
            for(var mode:MODES) {
                String converted=String.join("\n",convert("f.toml",text,mode));
                assertEquals(expected,python("import tomllib,json,sys; print(json.dumps(tomllib.loads(sys.stdin.read()),sort_keys=True))",converted),text);accepted++;
            }
        }
        assertEquals(54,accepted);
    }
    @Test void dockerCommentsDoNotEndAnInstructionAndOnlyHeaderDirectivesChangeEscapes()throws Exception {
        for(String header:List.of("# escape=\\","# EsCaPe = \\","# syntax=docker/dockerfile:1\n# escape = \\")) {
            String text=header+"\nFROM base\nRUN echo first \\\n# comment\n    second \\\n\n    third\n";
            for(var mode:MODES){var after=convert("Dockerfile",text,mode);assertTrue(after.contains("    second \\"));assertTrue(after.contains("    third"));}
        }
        String text="FROM base\n# escape=`\nRUN echo first \\\n    literal\n";
        for(var mode:MODES)assertEquals("    literal",convert("Dockerfile",text,mode).get(3));
        String heredoc="FROM base\nRUN <<'EOF'\n# escape=`\n    literal\nEOF\nRUN echo done\n";
        for(var mode:MODES)assertEquals(lines(heredoc).subList(2,5),convert("Dockerfile",heredoc,mode).subList(2,5));
        refused("Dockerfile","# syntax=custom/frontend\nFROM base\n    RUN literal\n");
        refused("Dockerfile","FROM base\nRUN echo first \\\n");
        for(String escape:List.of("\\",String.valueOf((char)96)))for(String suffix:List.of(""," \t")) {
            String quoted="# escape="+escape+"\nFROM base\n  RUN printf '%s' \"first"+escape+suffix
                +"\n    literal"+escape+suffix+"\n    last\"\nRUN <<'EOF'\n    payload\nEOF\n";
            for(var mode:MODES){var after=convert("Dockerfile",quoted,mode);assertEquals(lines(quoted).subList(3,5),after.subList(3,5));assertEquals("    payload",after.get(6));}
        }
        String physical="FROM base\nRUN <<EOF\nEO\\\nF\n    literal\nEOF\nRUN echo done\n";
        for(var mode:MODES)assertEquals(lines(physical).subList(2,6),convert("Dockerfile",physical,mode).subList(2,6));
        refused("Dockerfile","FROM base\nRUN cat <<EOF # header\n    literal\nEOF\n");
        String pair="FROM base\n  RUN echo \\\\\n  RUN echo done\n";
        assertEquals("    RUN echo done",convert("Dockerfile",pair,MODES.get(1)).get(2));
    }
    @Test void jsonValuesSurviveAllThreeConversionModes()throws Exception {
        requirePython();String text="{\n    \"x\": [\"a\\\\b\", \"quote\\\"\", 1],\n    \"y\": {\"literal\": \"   text\"}\n}\n";
        String oracle="import json,sys; print(json.dumps(json.load(sys.stdin),sort_keys=True))";
        for(var mode:MODES)assertEquals(python(oracle,text),python(oracle,String.join("\n",convert("f.json",text,mode))));
    }
    @Test void cssCustomPropertiesAndSassVariablesKeepInteriorWhitespace()throws Exception {
        for(String name:List.of("f.css","f.scss")) {
            String text=".a {\n    --value: first\n        literal\n        nested({ value: token; })\n    last;\n    color: red;\n}\n";
            for(var mode:MODES)assertEquals(lines(text).subList(2,5),convert(name,text,mode).subList(2,5));
            assertEquals(lines(text).subList(2,5),convert(name,text,DocumentFormatSpec.autoIndentation()).subList(2,5));
            String split=".a {\n    --value /* name */\n    /* comment */\n    : first\n        literal\n    last;\n    color: red;\n}\n";
            for(var mode:MODES)assertEquals(lines(split).subList(4,6),convert(name,split,mode).subList(4,6));
        }
        String sass="$value: first\n        literal\n    last;\n.a { color: red; }\n";
        for(var mode:MODES)assertEquals(lines(sass).subList(1,3),convert("f.scss",sass,mode).subList(1,3));
        refused("f.scss",".a {\n    content: \"#{call(\"inner\")}\";\n}\n");
        refused("f.css",".a {\n    --v\\61 lue: first\n        literal\n    last;\n}\n");
    }
    @Test void javascriptSlashGoalsCannotHideMultilineTemplateBoundaries()throws Exception {
        String t=String.valueOf((char)96);
        for(String name:List.of("f.js","f.ts")) {
            for(String operand:List.of("n++","n--",t+"4"+t)) {
                String source="function f() {\n    let n=4;\n    const value = "+operand+" / "+t+"2 / divisor\n    literal\n"+t+".length; // "+t+"\n    return value;\n}\n";
                for(var mode:MODES){var after=convert(name,source,mode);assertEquals("    literal",after.get(3));assertEquals(t+".length; // "+t,after.get(4));}
            }
            for(String operand:List.of("of","of++","await","yield","{ value: 4 }")) {
                String source="function f() {\n    const value = "+operand+" / "+t+"2 / divisor\n    literal\n"+t+".length; // "+t+"\n    return value;\n}\n";
                refused(name,source);
            }
            String known="function f() {\n    const pattern = /[\"'"+t+"]+/;\n    const s = "+t+"\n    literal\n"+t+";\n    return s;\n}\n";
            for(var mode:MODES)assertEquals("    literal",convert(name,known,mode).get(3));
            String shebang="#!/usr/bin/env node "+t+"\n"+known;
            for(var mode:MODES)assertEquals("    literal",convert(name,shebang,mode).get(4));
            for(String comment:List.of("<!-- "+t,"--> "+t,"// comment\u2028 const s = "+t))
                refused(name,comment+"\n    literal\n"+t+"; // "+t+"\n");
        }
    }
    private record Sample(String name,String text,int literalRow) {}
    @Test void physicalLineSeparatorsCannotHideCommentOrHeredocData()throws Exception {
        var cases=List.of(
            new Sample("f.sh","cat <<EOF\nEOF\r\n    literal\nEOF\n",-1),
            new Sample("f.sql","-- comment\r'fake\nSELECT 'first\n    literal\n' AS value; -- '\n",-1));
        for(var sample:cases) {
            var content=new ArrayList<String>();var separators=new ArrayList<String>();
            String text=sample.text();int from=0;
            for(int at=0;at<text.length();at++)if(text.charAt(at)=='\r'||text.charAt(at)=='\n') {
                content.add(text.substring(from,at));String ending=String.valueOf(text.charAt(at));
                if(text.charAt(at)=='\r'&&at+1<text.length()&&text.charAt(at+1)=='\n'){ending="\r\n";at++;}
                separators.add(ending);from=at+1;
            }
            content.add(text.substring(from));
            var model=new TextModel(new SimpleLineBuffer());
            var metadata=new dev.tuink.editor.storage.DocumentFileMetadata(StandardCharsets.UTF_8,dev.tuink.editor.storage.BomKind.NONE,"\n",separators);
            model.replaceLines(content,metadata);
            var tab=new EditorDocument(model).attach(LogicalEditorTextLayout::new,new EditorClipboard());
            tab.state().setCurrentResource(dev.tuink.storage.jvm.JvmDocumentStorage.resource(directory.resolve(sample.name())));
            for(var mode:MODES)assertThrows(IOException.class,()->tab.engine().prepareFormatChange(mode).perform(dev.tuink.editor.storage.StorageOperation.untracked()));
            assertEquals(content,model.snapshotLines());assertEquals(metadata,model.fileMetadata());assertFalse(tab.engine().undo());
            assertDoesNotThrow(()->tab.engine().prepareFormatChange(new DocumentFormatSpec(null,LineEndingPolicy.LF)).perform(dev.tuink.editor.storage.StorageOperation.untracked()));
        }
        String docker="FROM base\n    RUN echo ok\n";
        var model=new TextModel(new SimpleLineBuffer());var content=lines(docker);
        model.replaceLines(content,dev.tuink.editor.storage.DocumentFileMetadata.canonical(StandardCharsets.UTF_8,dev.tuink.editor.storage.BomKind.NONE,"\r\n",content.size()));
        var tab=new EditorDocument(model).attach(LogicalEditorTextLayout::new,new EditorClipboard());
        tab.state().setCurrentResource(dev.tuink.storage.jvm.JvmDocumentStorage.resource(directory.resolve("Dockerfile")));
        assertDoesNotThrow(()->tab.engine().prepareFormatChange(MODES.get(0)).perform(dev.tuink.editor.storage.StorageOperation.untracked()));
    }
    @Test void markdownFrontmatterMarkersInsideYamlScalarsRemainData()throws Exception {
        String source="---\ntext: |\n  ---\n  - item\n      - child\n  ...\n---\n- body\n- sibling\n";
        for(String input:List.of(source,"\uFEFF"+source))
            for(var mode:MODES)assertEquals(lines(input).subList(0,7),convert("f.md",input,mode).subList(0,7));
    }
    @Test void kotlinRawClosingQuotesAndQuotedNamesCannotExposeLiteralData()throws Exception {
        String d="\"".repeat(3),t=String.valueOf((char)96);
        for(int quotes=3;quotes<=12;quotes++) {
            String source="fun f() {\n    val a = "+d+"first"+"\"".repeat(quotes)+" // \" "+d
                +"\n    val b = "+d+"\n    literal\n"+d+" // "+d+"\n    println(a + b)\n}\n";
            for(var mode:MODES)assertEquals("    literal",convert("f.kt",source,mode).get(3));
        }
        String source="fun "+t+"name \" //"+t+"() {\n    val b = "+d+"\n    literal\n"+d+"\n    println(b)\n}\n";
        for(var mode:MODES)assertEquals("    literal",convert("f.kt",source,mode).get(2));
    }
    @Test void everyRegisteredFormatHasAnExplicitPreservationOrRefusalScenario()throws Exception {
        String tick=String.valueOf((char)96);
        var supported=List.of(
            new Sample("f.java","class C {\n    String s = \"\"\"\n    literal\n    \"\"\";\n    void f() {}\n}\n",2),
            new Sample("f.c","void f(void) {\n    const char *s = \"    literal\";\n    (void)s;\n}\n",-1),
            new Sample("f.cpp","void f() {\n    auto s = R\"tag(\n    literal\n)tag\";\n    (void)s;\n}\n",2),
            new Sample("f.py","def f():\n    s = \"\"\"\n    literal\n    \"\"\"\n    return s\n",2),
            new Sample("f.md","# Heading\n\n- item\n- sibling\n",-1),
            new Sample("f.js","function f() {\n    const s = "+tick+"\n    literal\n"+tick+";\n    return s;\n}\n",2),
            new Sample("f.ts","function f(): string {\n    const s = "+tick+"\n    literal\n"+tick+";\n    return s;\n}\n",2),
            new Sample("f.groovy","def f() {\n    def s = '''\n    literal\n'''\n    return s\n}\n",2),
            new Sample("f.sh","f() {\n    s='\n    literal\n'\n    printf '%s' \"$s\"\n}\nf\n",2),
            new Sample("f.sql","SELECT '\n    literal\n';\n",1),
            new Sample("f.go","package p\nfunc f() {\n    s := "+tick+"\n    literal\n"+tick+"\n    _ = s\n}\n",3),
            new Sample("f.rs","fn f() {\n    let s = r#\"\n    literal\n\"#;\n    let _ = s;\n}\n",2),
            new Sample("f.kt","fun f() {\n    val s = \"\"\"\n    literal\n\"\"\"\n    println(s)\n}\n",2),
            new Sample("f.proto","syntax = \"proto3\";\nmessage C {\n    string name = 1;\n    int32 count = 2;\n}\n",-1),
            new Sample("f.cs","class C {\n    string s = @\"first\n    literal\nlast\";\n    int count = 1;\n}\n",2),
            new Sample("f.dart","void f() {\n    var s = '''\n    literal\n''';\n    print(s);\n}\n",2),
            new Sample("f.css",".a {\n    content: \"    literal\";\n    color: red;\n}\n",-1),
            new Sample("f.scss",".a {\n    content: \"    literal\";\n    color: red;\n}\n",-1),
            new Sample("f.json","{\n    \"a\": \"    literal\",\n    \"b\": 2\n}\n",-1),
            new Sample("f.yaml","root:\n    value: |\n        literal\n",-1),
            new Sample("f.toml","a = '''\n    literal\n'''\n",1),
            new Sample("Dockerfile","FROM base\nRUN <<'EOF'\n    literal\nEOF\nRUN echo done\n",2));
        var seen=EnumSet.noneOf(LanguageId.class);
        for(var sample:supported) {
            var module=LanguageModules.forFileName(sample.name());seen.add(module.language());
            for(var mode:MODES) {
                if(mode.indentation()==IndentationPolicy.TABS&&(!module.indentationCapabilities().tabs()
                    ||module.language()==LanguageId.PYTHON&&mode.indentationAction()==IndentationAction.KEEP_COLUMNS)) {
                    assertThrows(IOException.class,()->convert(sample.name(),sample.text(),mode),sample.name());continue;
                }
                var converted=convert(sample.name(),sample.text(),mode);
                if(sample.literalRow()>=0)assertEquals(lines(sample.text()).get(sample.literalRow()),converted.get(sample.literalRow()),sample.name());
            }
            if(module.indentationCapabilities().autoformat()) {
                var converted=convert(sample.name(),sample.text(),DocumentFormatSpec.autoIndentation());
                if(sample.literalRow()>=0)assertEquals(lines(sample.text()).get(sample.literalRow()),converted.get(sample.literalRow()),sample.name());
            }
        }
        for(String name:List.of("f.csv","f.patch","Makefile","f.html","f.xml","f.php","f.rb","f.pl","f.swift","f.scala",
                "f.ini","f.conf","f.properties",".env",".gitignore",".editorconfig","f.tsv","f.f","f.for","f.cob","f.cbl",
                "f.sass","f.pug","f.jade","f.hs","f.lhs","f.fs","f.fsx","f.fsi","f.jsx","f.tsx")) {
            seen.add(LanguageModules.forFileName(name).language());refused(name,"    meaningful data\n");
        }
        for(String name:List.of("f.unknown","f.txt","git-commit-message")) {
            seen.add(LanguageModules.forFileName(name).language());
            assertThrows(IOException.class,()->convert(name,"    literal\n",MODES.get(0)));
            assertEquals(List.of("\tliteral",""),convert(name,"    literal\n",MODES.get(2)));
        }
        assertEquals(EnumSet.allOf(LanguageId.class),seen,"A newly registered format needs an explicit safety scenario");
    }
    private static void requirePython(){Assumptions.assumeTrue(Files.isExecutable(Path.of("/usr/bin/python3")));}
    private static String python(String program,String input)throws Exception{return run(List.of("/usr/bin/python3","-c",program),input);}
    private static String run(List<String> args,String input)throws Exception {
        var process=new ProcessBuilder(args).redirectErrorStream(true).start();
        try {process.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));process.getOutputStream().close();
            assertTrue(process.waitFor(10,TimeUnit.SECONDS),args.toString());String text=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
            assertEquals(0,process.exitValue(),text);return text;
        } finally {process.destroyForcibly();}
    }
}
