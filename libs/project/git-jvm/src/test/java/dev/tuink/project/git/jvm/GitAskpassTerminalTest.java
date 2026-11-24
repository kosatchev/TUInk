package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryNetwork;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitAskpassTerminalTest {
    @TempDir Path root;
    static final String SECRET="terminal-private-response";
    static final class Answers implements RepositoryNetwork.Authentication {
        final CompletableFuture<RepositoryNetwork.Prompt> requested=new CompletableFuture<>();
        final CompletableFuture<char[]> response=new CompletableFuture<>();
        public char[] answer(RepositoryNetwork.Prompt prompt)throws IOException,InterruptedException {requested.complete(prompt);try{return response.get();}catch(ExecutionException failure){throw new IOException("cancelled");}}
        public boolean externalAnswer(long id,char[] answer){return response.complete(answer.clone());}
    }
    String command(List<String> command){return command.stream().map(GitAskpass.Session::quote).collect(java.util.stream.Collectors.joining(" "));}
    Process terminal(List<String> command)throws Exception {
        var builder=new ProcessBuilder("script","--quiet","--return","--echo=never","--command",command(command),"/dev/null").redirectErrorStream(true);builder.environment().put("TERM","xterm-256color");builder.environment().put("HOME",root.toString());builder.environment().put("GIT_CONFIG_NOSYSTEM","1");builder.environment().put("GIT_CONFIG_GLOBAL",root.resolve("no-global").toString());return builder.start();
    }
    StringBuilder capture(Process process){var captured=new StringBuilder();Thread.startVirtualThread(()->{try{int ch;while((ch=process.getInputStream().read())>=0)synchronized(captured){captured.append((char)ch);}}catch(IOException ignored){}});return captured;}
    String observed(StringBuilder captured){synchronized(captured){return captured.toString();}}
    void await(StringBuilder captured,String expected)throws Exception {long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);while(System.nanoTime()<until){if(observed(captured).contains(expected))return;Thread.sleep(25);}fail("External prompt did not become ready");}
    @Test void explicitlyOpenedTerminalReturnsAHiddenAnswerAndClearsThePrompt()throws Exception {
        var answers=new Answers();
        try(var secrets=new GitNetworkSecrets();var session=new GitAskpass.Session(answers,secrets,()->false,root)){
            var original=new ProcessBuilder(session.environment().get("GIT_ASKPASS"),"SSH key passphrase").start();var prompt=answers.requested.get(10,TimeUnit.SECONDS);
            var external=terminal(session.externalCommand(prompt.id()));var output=capture(external);
            try{await(output,"Response:");external.getOutputStream().write((SECRET+"\n").getBytes(StandardCharsets.UTF_8));external.getOutputStream().flush();assertTrue(external.waitFor(10,TimeUnit.SECONDS));assertEquals(0,external.exitValue());
                assertTrue(original.waitFor(10,TimeUnit.SECONDS));assertEquals(0,original.exitValue());assertTrue(java.security.MessageDigest.isEqual((SECRET+"\n").getBytes(StandardCharsets.UTF_8),original.getInputStream().readAllBytes()),"Wrong askpass response");assertFalse(observed(output).contains(SECRET));
            }finally{external.destroyForcibly();original.destroyForcibly();}
        }
    }
    @Test void closingTheOwningSessionEndsAnExternalPromptWithoutWaitingForInput()throws Exception {
        var answers=new Answers();var secrets=new GitNetworkSecrets();var session=new GitAskpass.Session(answers,secrets,()->false,root);Process original=null,external=null;
        try{original=new ProcessBuilder(session.environment().get("GIT_ASKPASS"),"SSH key passphrase").start();var prompt=answers.requested.get(10,TimeUnit.SECONDS);external=terminal(session.externalCommand(prompt.id()));var output=capture(external);await(output,"Response:");session.close();answers.response.complete(null);assertTrue(external.waitFor(5,TimeUnit.SECONDS));assertNotEquals(0,external.exitValue());assertTrue(original.waitFor(5,TimeUnit.SECONDS));assertNotEquals(0,original.exitValue());}
        finally{session.close();secrets.close();answers.response.complete(null);if(original!=null)original.destroyForcibly();if(external!=null)external.destroyForcibly();}
    }
    @Test void configuredTtyHelperCanUsePinentryOnTheExplicitSystemTerminal()throws Exception {
        Path helper=root.resolve("credential-helper");
        Files.writeString(helper,"#!/bin/sh\nif test \"$1\" != get; then exit 0; fi\nif test -z \"$GPG_TTY\"; then exit 1; fi\nreply=$(printf '%s\\n' 'SETTITLE Private Git fixture' 'SETDESC Unlock the fixture helper' 'SETPROMPT Fixture unlock:' 'GETPIN' 'BYE' | pinentry-curses --ttyname \"$GPG_TTY\" --ttytype xterm-256color) || exit 1\ncase \"$reply\" in *'D fixture-unlock'*) printf '%s\\n' username=fixture-user password="+SECRET+";; *) exit 1;; esac\n");assertTrue(helper.toFile().setExecutable(true));
        new ProcessBuilder("git","init","-b","main",root.toString()).start().waitFor();new ProcessBuilder("git","-C",root.toString(),"config","credential.helper",helper.toString()).start().waitFor();
        var answers=new Answers();try(var secrets=new GitNetworkSecrets();var session=new GitAskpass.Session(answers,secrets,()->false,root)){
            var original=new ProcessBuilder(session.environment().get("GIT_ASKPASS"),"Password for 'https://fixture-user@localhost':").start();var prompt=answers.requested.get(10,TimeUnit.SECONDS);var external=terminal(session.externalCommand(prompt.id()));var output=capture(external);
            try{await(output,"Fixture unlock");external.getOutputStream().write("fixture-unlock\r".getBytes(StandardCharsets.UTF_8));external.getOutputStream().flush();assertTrue(external.waitFor(15,TimeUnit.SECONDS),()->observed(output).replace(SECRET,"[response]").replace("fixture-unlock","[unlock]"));assertEquals(0,external.exitValue());assertTrue(original.waitFor(10,TimeUnit.SECONDS));assertTrue(java.security.MessageDigest.isEqual((SECRET+"\n").getBytes(StandardCharsets.UTF_8),original.getInputStream().readAllBytes()),"Helper response mismatch");assertFalse(observed(output).contains(SECRET));assertFalse(observed(output).contains("fixture-unlock"));}
            finally{external.destroyForcibly();original.destroyForcibly();}
        }
    }
}
