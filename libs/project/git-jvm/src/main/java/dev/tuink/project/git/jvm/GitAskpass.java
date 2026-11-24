package dev.tuink.project.git.jvm;

import dev.tuink.project.git.RepositoryNetwork;
import java.net.*;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/** Git/SSH askpass over an authenticated loopback channel. Credentials are never command arguments or files. */
public final class GitAskpass {
    private GitAskpass(){}
    private static final AtomicLong IDS=new AtomicLong();
    private static final Set<Session> ACTIVE=ConcurrentHashMap.newKeySet();
    public static List<String> terminalCommand(long id){for(var session:ACTIVE)if(session.pending.containsKey(id))return session.externalCommand(id);return List.of();}
    public static List<String> clientCommand(){
        if("runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode")))return List.of(ProcessHandle.current().info().command().orElseThrow(),"--internal-git-askpass");
        var paths=new LinkedHashSet<String>(Arrays.asList(System.getProperty("java.class.path").split(java.util.regex.Pattern.quote(File.pathSeparator))));
        for(Class<?> type:List.of(GitAskpass.class,RepositoryNetwork.class))try{paths.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());}catch(Exception ignored){}
        return List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",String.join(File.pathSeparator,paths),GitAskpass.class.getName());
    }
    public static void main(String[] args){System.exit(client(args));}
    /** Kept explicitly reachable by the native launcher's internal helper entry point. */
    public static int client(String[] args){
        try{
            boolean terminal=args.length>0&&args[0].equals("--terminal-response");int at=terminal?1:0;
            if(args.length<at+3)return 2;
            try(var socket=new Socket()){socket.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),Integer.parseInt(args[at])),5000);socket.setSoTimeout(300000);
                var out=new DataOutputStream(socket.getOutputStream());var in=new DataInputStream(socket.getInputStream());out.writeUTF(args[at+1]);out.writeByte(terminal?'E':'P');out.writeUTF(args[at+2]);out.flush();
                if(terminal){
                    if(!in.readBoolean())return 1;String message=in.readUTF();Path directory=Path.of(in.readUTF());
                    return terminalReply(in,out,message,directory);
                }
                if(!in.readBoolean())return 1;String reply=in.readUTF();System.out.print(reply);System.out.print('\n');System.out.flush();return 0;
            }
        }catch(Exception failure){return 1;}
    }
    private static int terminalReply(DataInputStream in,DataOutputStream out,String message,Path directory)throws Exception {
        var child=new java.util.concurrent.atomic.AtomicReference<Process>();
        var response=new FutureTask<char[]>(()->{
            char[] supplied=credentialHelper(message,directory,child);if(supplied!=null)return supplied;
            var console=System.console();return console==null?null:console.readPassword("%s%nResponse: ",message);
        });
        var accepted=new FutureTask<Boolean>(in::readBoolean);Thread.startVirtualThread(response);Thread.startVirtualThread(accepted);
        char[] value=null;
        try{
            while(!response.isDone()){if(accepted.isDone())return 1;Thread.sleep(25);}
            value=response.get();if(value==null)return 1;out.writeUTF(new String(value));out.flush();return accepted.get()?0:1;
        }finally{
            if(value!=null)Arrays.fill(value,'\0');var process=child.get();if(process!=null&&process.isAlive()){process.descendants().forEach(ProcessHandle::destroy);process.destroy();}response.cancel(true);
        }
    }
    /** A configured helper may use pinentry on the explicitly opened terminal. Its stdout stays private. */
    private static char[] credentialHelper(String prompt,Path directory,java.util.concurrent.atomic.AtomicReference<Process> child){
        try{
            var match=java.util.regex.Pattern.compile("https?://[^'\\s]+",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(prompt);if(!match.find())return null;
            var uri=java.net.URI.create(match.group());if(uri.getHost()==null)return null;
            var clean=new java.net.URI(uri.getScheme(),null,uri.getHost(),uri.getPort(),uri.getPath(),null,null);
            var builder=new ProcessBuilder("git","credential","fill").directory(directory.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT);
            builder.environment().remove("GIT_ASKPASS");builder.environment().remove("SSH_ASKPASS");builder.environment().put("GIT_TERMINAL_PROMPT","0");
            var tty=new ProcessBuilder("tty").redirectInput(ProcessBuilder.Redirect.INHERIT).start();String name=new String(tty.getInputStream().readAllBytes(),StandardCharsets.UTF_8).strip();if(tty.waitFor()==0)builder.environment().put("GPG_TTY",name);
            var process=builder.start();child.set(process);process.getOutputStream().write(("url="+clean+"\n\n").getBytes(StandardCharsets.UTF_8));process.getOutputStream().close();byte[] output=process.getInputStream().readNBytes(65537);if(process.waitFor()!=0||output.length>65536)return null;
            String field=prompt.toLowerCase(Locale.ROOT).contains("username")?"username=":"password=";
            for(String line:new String(output,StandardCharsets.UTF_8).split("\n"))if(line.startsWith(field))return line.substring(field.length()).toCharArray();return null;
        }catch(Exception unavailable){return null;}
    }
    static final class Session implements AutoCloseable {
        private final ServerSocket server;
        private final Set<Socket> clients=ConcurrentHashMap.newKeySet();
        private final Map<Long,RepositoryNetwork.Prompt> pending=new ConcurrentHashMap<>();
        private final RepositoryNetwork.Authentication authentication;
        private final GitNetworkSecrets secrets;
        private final BooleanSupplier stopped;
        private final String token=UUID.randomUUID().toString()+UUID.randomUUID();
        private final AtomicLong sequence=new AtomicLong();
        private volatile boolean closed;
        private final Path directory,script,working;
        Session(RepositoryNetwork.Authentication authentication,GitNetworkSecrets secrets,BooleanSupplier stopped)throws IOException{this(authentication,secrets,stopped,Path.of(System.getProperty("user.dir")));}
        Session(RepositoryNetwork.Authentication authentication,GitNetworkSecrets secrets,BooleanSupplier stopped,Path working)throws IOException {
            this.working=working;this.authentication=authentication;this.secrets=secrets;this.stopped=stopped;
            directory=Files.createTempDirectory("tuink-askpass-");Files.setPosixFilePermissions(directory,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            server=new ServerSocket(0,8,InetAddress.getByName("127.0.0.1"));script=directory.resolve("askpass");
            var command=new ArrayList<>(clientCommand());command.add(Integer.toString(server.getLocalPort()));command.add(token);
            Files.writeString(script,"#!/bin/sh\nexec "+command.stream().map(Session::quote).collect(java.util.stream.Collectors.joining(" "))+" \"$@\"\n",StandardCharsets.UTF_8);
            Files.setPosixFilePermissions(script,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            ACTIVE.add(this);Thread.startVirtualThread(this::accept);
        }
        Map<String,String> environment(){return Map.of("GIT_ASKPASS",script.toString(),"SSH_ASKPASS",script.toString(),"SSH_ASKPASS_REQUIRE","force","DISPLAY",System.getenv().getOrDefault("DISPLAY",":tuink"));}
        List<String> externalCommand(long id){var list=new ArrayList<>(clientCommand());list.addAll(List.of("--terminal-response",Integer.toString(server.getLocalPort()),token,Long.toString(id)));return List.copyOf(list);}
        private void accept(){while(!closed)try{var client=server.accept();clients.add(client);Thread.startVirtualThread(()->handle(client));}catch(IOException ended){if(!closed)close();}}
        private void handle(Socket socket){
            try(socket){socket.setSoTimeout(300000);var in=new DataInputStream(socket.getInputStream());var out=new DataOutputStream(socket.getOutputStream());
                if(!java.security.MessageDigest.isEqual(token.getBytes(StandardCharsets.US_ASCII),in.readUTF().getBytes(StandardCharsets.US_ASCII)))return;
                int kind=in.readUnsignedByte();String value=in.readUTF();
                if(kind=='E'){
                    long id=Long.parseLong(value);var prompt=pending.get(id);out.writeBoolean(prompt!=null);if(prompt==null){out.flush();return;}out.writeUTF(prompt.message());out.writeUTF(working.toString());out.flush();
                    char[] answer=in.readUTF().toCharArray();try{out.writeBoolean(!closed&&!stopped.getAsBoolean()&&authentication.externalAnswer(id,answer));out.flush();}finally{Arrays.fill(answer,'\0');}return;
                }
                if(kind!='P'||closed||stopped.getAsBoolean())return;
                long id=IDS.incrementAndGet();String message=secrets.safe(value);if(message.length()>2048)message=message.substring(0,2048);
                var prompt=new RepositoryNetwork.Prompt(id,"Git authentication",message,value.toLowerCase(Locale.ROOT).contains("yes/no"));pending.put(id,prompt);
                char[] answer=null;
                try{answer=authentication.answer(prompt);boolean accepted=answer!=null&&!closed&&!stopped.getAsBoolean()&&answer.length<=4096;
                    if(accepted)for(char c:answer)if(c=='\n'||c=='\r'||c==0)accepted=false;
                    out.writeBoolean(accepted);if(accepted){secrets.answer(answer);out.writeUTF(new String(answer));}out.flush();
                }finally{if(answer!=null)Arrays.fill(answer,'\0');pending.remove(id);authentication.released(id);}
            }catch(Exception ignored){}finally{clients.remove(socket);}
        }
        static String quote(String value){return "'"+value.replace("'","'\\''")+"'";}
        @Override public void close(){if(closed)return;closed=true;ACTIVE.remove(this);try{server.close();}catch(IOException ignored){}for(var socket:clients)try{socket.close();}catch(IOException ignored){}try{Files.deleteIfExists(script);Files.deleteIfExists(directory);}catch(IOException ignored){}}
    }
}
