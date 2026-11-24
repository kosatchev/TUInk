package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryNetwork.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitNetworkAuthenticationTest {
    @TempDir Path root;
    static final String USER="fixture-user",SECRET="fixture-network-password-25";
    GitNetworkTest fixture;
    Process server;
    String url;
    Path ca;
    @BeforeEach void setup()throws Exception {
        fixture=new GitNetworkTest();fixture.root=root;fixture.fixture();
        Path checkout=Path.of(System.getProperty("user.dir")).toAbsolutePath();while(!Files.exists(checkout.resolve("settings.gradle")))checkout=checkout.getParent();
        server=new ProcessBuilder("python3",checkout.resolve("verification/ui/git_network_fixture.py").toString(),"--root",root.toString()).redirectError(root.resolve("server.log").toFile()).start();
        String ready=new BufferedReader(new InputStreamReader(server.getInputStream(),StandardCharsets.UTF_8)).readLine();assertNotNull(ready,()->{try{return Files.readString(root.resolve("server.log"));}catch(IOException e){return "fixture failed";}});
        url=field(ready,"https");ca=Path.of(field(ready,"ca"));fixture.git(fixture.work,"config","--global","http.sslCAInfo",ca.toString());fixture.git(fixture.work,"config","remote.origin.url",url);
        fixture.git(fixture.work,"config","credential.helper","");fixture.git(fixture.work,"config","--global","credential.helper","");
    }
    @AfterEach void stop(){if(server!=null){server.destroy();try{if(!server.waitFor(5,TimeUnit.SECONDS))server.destroyForcibly();}catch(InterruptedException e){Thread.currentThread().interrupt();}}}
    static String field(String json,String name){var m=java.util.regex.Pattern.compile("\\\""+name+"\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"").matcher(json);assertTrue(m.find(),json);return m.group(1);}
    @Test void existingCredentialHelperWorksOverTrustedHttpsWithoutInteractiveRequests()throws Exception {
        Path helper=root.resolve("credential-helper");Files.writeString(helper,"#!/bin/sh\nif test \"$1\" = get; then printf '%s\\n' username="+USER+" password="+SECRET+"; fi\n");assertTrue(helper.toFile().setExecutable(true));fixture.git(fixture.work,"config","credential.helper",helper.toString());String config=Files.readString(fixture.work.resolve(".git/config"));
        var p=fixture.plan(Action.FETCH);var result=fixture.write(p);assertTrue(result.succeeded(),result.message());assertEquals(config,Files.readString(fixture.work.resolve(".git/config")));assertFalse(result.toString().contains(SECRET));
    }
    @Test void sequentialUsernameAndPasswordRequestsUseAskpassAndNeverEnterLogsOrConfig()throws Exception {
        var requests=new CopyOnWriteArrayList<Prompt>();var output=new StringBuilder();var auth=new Authentication(){
            public char[] answer(Prompt prompt){requests.add(prompt);return (prompt.message().toLowerCase(Locale.ROOT).contains("username")?USER:SECRET).toCharArray();}
            public Authentication nonInteractive(){return this;}
        };
        String config=Files.readString(fixture.work.resolve(".git/config"));var prepared=assertInstanceOf(PlanReady.class,fixture.service.prepareNetwork(fixture.selection(Action.PUSH,"main","https-published",false,List.of()),auth,()->false));
        var monitor=new RepositoryOperation.Monitor(){public void output(RepositoryOperation.Stream stream,byte[] bytes,int off,int length){output.append(new String(bytes,off,length,StandardCharsets.UTF_8));}};
        var result=fixture.service.networkWrite(prepared.plan(),auth,monitor,()->false);assertTrue(result.succeeded(),result.message());assertTrue(requests.stream().anyMatch(p->p.message().toLowerCase(Locale.ROOT).contains("username")));assertTrue(requests.stream().anyMatch(p->p.message().toLowerCase(Locale.ROOT).contains("password")));
        assertEquals(config,Files.readString(fixture.work.resolve(".git/config")));assertFalse(output.toString().contains(SECRET));assertFalse(result.toString().contains(SECRET));assertFalse(Files.readString(root.resolve("server.log")).contains(SECRET));assertEquals(fixture.head(fixture.work),fixture.git(fixture.bare,"rev-parse","https-published").strip());
    }
    @Test void cancellingAnAuthenticationRequestDoesNotHangOrInventSuccess()throws Exception {
        var result=fixture.service.prepareNetwork(fixture.selection(Action.PUSH,"main","cancelled",false,List.of()),prompt->null,()->false);assertInstanceOf(Failure.class,result);assertEquals("",fixture.git(fixture.bare,"for-each-ref","--format=%(refname)","refs/heads/cancelled"));assertFalse(result.toString().contains(SECRET));
    }
    @Test void transportErrorsAfterReceivingAWriteAreCheckedAgainstTheServerOid()throws Exception {
        Path wrapper=root.resolve("git-receipt-wrapper");Files.writeString(wrapper,"#!/bin/sh\n/usr/bin/git \"$@\"\nstatus=$?\nfor arg do if test \"$arg\" = push && test $status = 0; then printf '%s\\n' 'connection interrupted after sending' >&2; exit 128; fi; done\nexit $status\n");assertTrue(wrapper.toFile().setExecutable(true));
        fixture.git(fixture.work,"config","remote.origin.url",fixture.bare.toString());var p=fixture.plan(fixture.selection(Action.PUSH,"main","received",false,List.of()));var service=new GitCliRepositoryService(wrapper.toString(),fixture.env,java.time.Duration.ofSeconds(15),8*1024*1024,65536,5000);
        var result=service.networkWrite(p,Authentication.NONE,RepositoryOperation.Monitor.NONE,()->false);assertEquals(RepositoryStage.Outcome.APPLIED,result.outcome(),result.message());assertTrue(result.succeeded(),result.message());assertEquals(fixture.head(fixture.work),fixture.git(fixture.bare,"rev-parse","received").strip());
    }
}
