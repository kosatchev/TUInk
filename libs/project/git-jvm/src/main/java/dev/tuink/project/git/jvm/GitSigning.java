package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositorySigning.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Public signing configuration and native verification; no key material is read by TUInk. */
final class GitSigning extends GitLocalOperation<Plan> {
    private static final Set<String> KEYS=Set.of("gpg.format","user.signingkey","commit.gpgsign","tag.gpgsign");
    GitSigning(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout){super(service,process,timeout,writeTimeout);}
    private static String value(GitReadContext read,String key)throws IOException,InterruptedException {
        var output=read.run(true,"config","--null","--get",key);
        if(output.exitCode()==1)return "";
        if(output.exitCode()!=0||output.stdout().length>4096)throw GitReadContext.invalid("Cannot read signing configuration");
        String text=GitReadContext.utf8(output.stdout());return text.endsWith("\0")?text.substring(0,text.length()-1):text;
    }
    private static boolean bool(GitReadContext read,String key)throws IOException,InterruptedException {
        var output=read.run(true,"config","--bool","--get",key);
        if(output.exitCode()==1)return false;if(output.exitCode()!=0)throw GitReadContext.invalid("Invalid signing boolean: "+key);
        return GitReadContext.utf8(output.stdout()).strip().equals("true");
    }
    private static String protectedVersion(GitReadContext read)throws IOException,InterruptedException {
        return hash(zeros(read.query(true,"config","--null","--list")).stream()
            .filter(row->!KEYS.contains(row.split("\n",2)[0])).toList().toString());
    }
    Settings settings(RepositoryBranches.Request context,BooleanSupplier stop)throws IOException,InterruptedException {
        var read=read(context.location(),stop);read.verify(context.head());String version=config(read);
        String format=value(read,"gpg.format"),key=value(read,"user.signingkey");boolean commits=bool(read,"commit.gpgsign"),tags=bool(read,"tag.gpgsign");
        if(format.isBlank())format="openpgp";
        var details=List.of("Effective format: "+format,"Public key identifier: "+(key.isBlank()?"native default":key),
            "Commit signing: "+commits,"Tag signing: "+tags,"Repository overrides · Inherit removes the local override",
            "System keyring / agent / native signing provider · secrets are never stored here");
        read.verify(context.head());if(!version.equals(config(read)))throw GitReadContext.changed("Signing configuration changed; Refresh");
        var overrides=new LinkedHashMap<String,String>();for(String name:KEYS){var local=read.run(true,"config","--local","--get",name);if(local.exitCode()==0)overrides.put(name,GitReadContext.utf8(local.stdout()).stripTrailing());else if(local.exitCode()!=1)throw GitReadContext.invalid("Cannot read repository signing override");}
        return new Settings(context,format,key,commits,tags,version,protectedVersion(read),overrides,details);
    }
    Plan prepare(Spec spec,BooleanSupplier stop)throws IOException,InterruptedException {
        if(!Set.of("inherit","openpgp","ssh","x509").contains(spec.format()))throw GitReadContext.invalid("Choose Inherit, OpenPGP, SSH or X.509");
        new Options(Policy.SIGN,spec.key());var context=spec.before().context();var read=read(context.location(),stop);
        if(!settings(context,stop).version().equals(spec.before().version()))throw GitReadContext.changed("Signing settings changed; Refresh");
        var lease=lease(state(context,stop),List.of(),stop);
        return new Plan(spec,lease,spec.before().version(),List.of("Repository signing overrides", "Format: "+spec.format(),
            "Key: "+(spec.key().isBlank()?"inherit":spec.key()),"Commits: "+spec.commits(),"Tags: "+spec.tags(),
            "Index, HEAD, files and editor history stay unchanged"));
    }
    @Override void validate(Plan plan,GitReadContext read,BooleanSupplier stop)throws IOException,InterruptedException {
        if(!config(read).equals(plan.spec().before().version()))throw GitReadContext.changed("Signing configuration changed; Review again");
    }
    @Override GitProcess.Output execute(Plan plan,GitReadContext read,long deadline,BooleanSupplier stop,RepositoryOperation.Monitor monitor)throws IOException,InterruptedException {
        Path file=Path.of(java.net.URI.create(plan.location().commonDirectory())).resolve("config");
        try(var transaction=new GitConfigFile(file)) {
            current(plan.lease(),stop);Path candidate=transaction.candidate;
            var values=new LinkedHashMap<String,String>();var spec=plan.spec();
            values.put("gpg.format",spec.format().equals("inherit")?null:spec.format());values.put("user.signingkey",spec.key().isBlank()?null:spec.key());
            values.put("commit.gpgsign",spec.commits()==Policy.INHERIT?null:Boolean.toString(spec.commits()==Policy.SIGN));
            values.put("tag.gpgsign",spec.tags()==Policy.INHERIT?null:Boolean.toString(spec.tags()==Policy.SIGN));
            for(var e:values.entrySet()) {
                var args=new ArrayList<>(List.of("config","--file",candidate.toString(),e.getValue()==null?"--unset-all":"--replace-all",e.getKey()));if(e.getValue()!=null)args.add(e.getValue());
                var output=process.write(read.root(),args,new byte[0],null,deadline,stop);
                if(output.exitCode()!=0&&!(e.getValue()==null&&output.exitCode()==5))throw GitReadContext.invalid("Cannot prepare signing configuration");
            }
            transaction.publish(()->{
                GitWriteCoordinator.check(deadline,stop);current(plan.lease(),stop);
                monitor.phase(RepositoryOperation.Phase.PUBLISHING);
            });
            return new GitProcess.Output(0,new byte[0],new byte[0]);
        }
    }
    @Override String domain(Plan plan,GitReadContext read)throws IOException,InterruptedException{return config(read);}
    @Override boolean configurationExpected(Plan plan,Observed now)throws IOException,InterruptedException {
        return protectedVersion(read(plan.location(),()->false)).equals(plan.spec().before().protectedVersion());
    }
    @Override boolean expected(Plan plan,Observed now)throws IOException,InterruptedException {
        if(!now.refs().equals(plan.lease().refs())||!now.state().snapshot().head().equals(plan.head())||!now.state().snapshot().entries().equals(plan.lease().before().snapshot().entries()))return false;
        var read=read(plan.location(),()->false);var spec=plan.spec();var local=new LinkedHashMap<String,String>();
        local.put("gpg.format",spec.format().equals("inherit")?"":spec.format());local.put("user.signingkey",spec.key());
        local.put("commit.gpgsign",spec.commits()==Policy.INHERIT?"":Boolean.toString(spec.commits()==Policy.SIGN));
        local.put("tag.gpgsign",spec.tags()==Policy.INHERIT?"":Boolean.toString(spec.tags()==Policy.SIGN));
        for(var e:local.entrySet()) {
            var output=read.run(true,"config","--local","--get-all",e.getKey());
            if(e.getValue().isEmpty()?output.exitCode()!=1:output.exitCode()!=0||!GitReadContext.utf8(output.stdout()).equals(e.getValue()+"\n"))return false;
        }
        return true;
    }
    Verification verify(RepositoryRefs.Target target,BooleanSupplier stop)throws IOException,InterruptedException {
        var read=read(target.location(),stop);new GitInspect(read,5000).verify(target);String config=config(read);
        String type=target.tag()&&!target.objectId().equals(target.commitId())?"tag":"commit",id=type.equals("tag")?target.objectId():target.commitId();
        String object=GitReadContext.utf8(read.object(type,id,1024*1024));
        boolean signed=type.equals("tag")?object.contains("\n-----BEGIN "):object.substring(0,Math.max(0,object.indexOf("\n\n"))).contains("\ngpgsig ");
        if(!signed)return new Verification(target,Status.UNSIGNED,"","","No signature",List.of("Object @"+id,"Unsigned "+type));
        var output=read.run(true,type.equals("tag")?"verify-tag":"verify-commit","--raw",id);
        String diagnostic=GitNetworkSecrets.display(GitReadContext.utf8(output.stdout())+GitReadContext.utf8(output.stderr()));
        Status status;String signer="",fingerprint="",trust="Not established";
        if(type.equals("commit")) {
            var fields=zeros(read.query(true,"log","-1","-z","--no-show-signature","--format=%G?%x00%GS%x00%GF%x00%GT",id,"--"));
            if(fields.size()<4)throw GitReadContext.invalid("Invalid signature verification response");
            String code=fields.get(0);signer=fields.get(1);fingerprint=fields.get(2);trust=fields.get(3);
            status=output.exitCode()==0&&(code.equals("G")||code.equals("U"))?Status.VALID:Set.of("B","X","Y","R").contains(code)?Status.INVALID:Status.UNVERIFIED;
        }else {
            status=output.exitCode()==0?Status.VALID:diagnostic.contains("BADSIG")||diagnostic.contains("REVKEYSIG")||diagnostic.contains("EXPKEYSIG")||diagnostic.contains("Signature verification failed: incorrect signature")?Status.INVALID:Status.UNVERIFIED;
            for(String line:diagnostic.lines().toList()) {
                if(line.startsWith("[GNUPG:] VALIDSIG "))fingerprint=line.split(" ")[2];
                if(line.startsWith("[GNUPG:] GOODSIG "))signer=line.substring(line.indexOf(' ',18)+1);
                if(line.startsWith("[GNUPG:] TRUST_"))trust=line.substring(9);
                var ssh=java.util.regex.Pattern.compile("^Good \"git\" signature for (.+) with \\S+ key (SHA256:\\S+)$").matcher(line);
                if(ssh.matches()&&status==Status.VALID){signer=ssh.group(1);fingerprint=ssh.group(2);trust="Accepted by Git's allowed signers policy";}
            }
        }
        new GitInspect(read,5000).verify(target);if(!config.equals(config(read)))throw GitReadContext.changed("Verification configuration changed; verify again");
        return new Verification(target,status,signer,fingerprint,trust,List.of("Object @"+id,"Cryptographic status: "+status,"Trust: "+trust,"Signer: "+signer,"Fingerprint: "+fingerprint,diagnostic));
    }
}
