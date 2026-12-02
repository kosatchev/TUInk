package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryNetwork;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import dev.tuiframe.geometry.Rect;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitAuthenticationIntegrationTest {
    @TempDir Path root;
    static final String USER="fixture-user",SECRET="fixture-network-password-25";
    GitNetworkIntegrationTest support;
    Process server;
    String url;
    Path ca;
    @BeforeEach void https()throws Exception{
        support=new GitNetworkIntegrationTest();support.root=root;Path checkout=Path.of(System.getProperty("user.dir")).toAbsolutePath();while(!Files.exists(checkout.resolve("settings.gradle")))checkout=checkout.getParent();
        server=new ProcessBuilder("python3",checkout.resolve("verification/ui/git_network_fixture.py").toString(),"--root",root.resolve("https").toString()).redirectError(root.resolve("https.log").toFile()).start();
        var reader=new BufferedReader(new InputStreamReader(server.getInputStream(),StandardCharsets.UTF_8));String ready=reader.readLine();assertNotNull(ready);url=field(ready,"https");ca=Path.of(field(ready,"ca"));
    }
    @AfterEach void stop(){if(server!=null){server.destroy();try{if(!server.waitFor(5,TimeUnit.SECONDS))server.destroyForcibly();}catch(InterruptedException e){Thread.currentThread().interrupt();}}}
    static String field(String json,String name){var m=java.util.regex.Pattern.compile("\\\""+name+"\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"").matcher(json);assertTrue(m.find());return m.group(1);}
    void apply(EditorWindowFixture w){w.frame();var s=w.ui.gitDialog;s.focus.focus(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope(),GitDialogs.Target.APPLY);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));}
    void configure()throws Exception{support.git(root,"config","remote.origin.url",url);support.git(root,"config","http.sslCAInfo",ca.toString());support.git(root,"config","credential.helper","");}
    void request(EditorWindowFixture w)throws Exception {configure();support.global(w,TuinkCommand.GIT_PUSH);support.loaded(w);w.ui.gitDialog.field(GitDialogs.Target.EMAIL).set("authenticated");apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.AUTH);}
    void answer(EditorWindowFixture w,String value)throws Exception{var s=w.ui.gitDialog;w.event(new TextInput(value));w.command(TuinkCommand.EDIT_SELECT_ALL);w.command(TuinkCommand.EDIT_COPY);assertNotEquals(value,w.host.clipboard.text());w.frame();assertFalse(java.util.stream.IntStream.range(0,w.height).mapToObj(w::screenRow).anyMatch(row->row.contains(value)));w.event(KeyStroke.of(KeyStroke.Key.ENTER));}
    @Test void usernameAndPasswordUseTheCommonMaskedWidgetAndReturnToTheSameForm()throws Exception{
        try(var w=support.fixture()){
            request(w);assertTrue(w.ui.gitDialog.authentication().prompt.message().toLowerCase(Locale.ROOT).contains("username"));answer(w,USER);
            w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.AUTH&&w.ui.gitDialog.authentication().prompt.message().toLowerCase(Locale.ROOT).contains("password"));answer(w,SECRET);
            w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.NETWORK&&!w.ui.gitDialog.loading&&w.ui.gitDialog.network().plan!=null);
            w.frame();assertEquals(GitDialogs.Target.APPLY,w.ui.gitDialog.focus.focused().orElseThrow());w.event(KeyStroke.of(KeyStroke.Key.ENTER));support.finished(w);assertFalse(Files.readString(root.resolve(".git/config")).contains(SECRET));assertEquals(support.git(root,"rev-parse","HEAD").strip(),support.git(root.resolve("https/server.git"),"rev-parse","authenticated").strip());assertFalse(w.ui.gitOperation.message().contains(SECRET));
        }
    }
    @Test void closingTheWindowCancelsTheAuthenticationAndClearsTheMaskedField()throws Exception{
        var w=support.fixture();GitDialogs.State auth;
        try{request(w);auth=w.ui.gitDialog;w.event(new TextInput("pending-close-secret"));}
        finally{w.close();}
        assertEquals("",auth.field(GitDialogs.Target.SECRET).text());assertEquals("",support.git(root.resolve("https/server.git"),"for-each-ref","--format=%(refname)","refs/heads/authenticated"));
    }
    @Test void cancellingTheAuthenticationDialogKeepsTheSourceAndDoesNotWriteARef()throws Exception{
        try(var w=support.fixture()){
            var source=w.active();w.event(new TextInput("draft "));request(w);w.event(new TextInput("cancelled-secret"));w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.NETWORK&&!w.ui.gitDialog.loading);assertTrue(w.ui.gitDialog.error.toLowerCase(Locale.ROOT).contains("authentication"));w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertSame(source,w.selected());assertEquals("draft base",source.tabSession().model().getLine(0));assertEquals("",support.git(root.resolve("https/server.git"),"for-each-ref","--format=%(refname)","refs/heads/authenticated"));
        }
    }
}
