package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** Keys remain in the native signing provider; only public configuration is retained. */
public final class RepositorySigning {
    private RepositorySigning() {}
    public enum Policy { INHERIT, SIGN, UNSIGNED }
    public enum Status { UNSIGNED, VALID, INVALID, UNVERIFIED }
    public record Options(Policy policy,String key) {
        public static final Options INHERIT=new Options(Policy.INHERIT,"");
        public Options { Objects.requireNonNull(policy);Objects.requireNonNull(key);
            if(key.indexOf('\0')>=0||key.length()>4096||key.codePoints().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Invalid signing key identifier"); }
    }
    public record Settings(RepositoryBranches.Request context,String format,String key,boolean commits,
            boolean tags,String version,String protectedVersion,java.util.Map<String,String> overrides,List<String> details) {
        public Settings {overrides=java.util.Map.copyOf(overrides);details=List.copyOf(details);}
    }
    public record Spec(Settings before,String format,String key,Policy commits,Policy tags) {}
    public record Plan(Spec spec,RepositoryLocal.Lease lease,String beforeDomain,List<String> details)
            implements RepositoryLocal.Request {
        public Plan { details=List.copyOf(details); }
        public boolean changesFiles(){return false;}
        public String label(){return "Signing settings";}
        public String target(){return "Repository · "+spec.format();}
    }
    public record Verification(RepositoryRefs.Target target,Status status,String signer,String fingerprint,
            String trust,List<String> details) {public Verification {details=List.copyOf(details);}}
    public sealed interface Result permits Ready,Prepared,Verified,Failure {}
    public record Ready(Settings settings) implements Result {}
    public record Prepared(Plan plan) implements Result {}
    public record Verified(Verification verification) implements Result {}
    public record Failure(RepositoryService.Problem problem,String message) implements Result {}
}
