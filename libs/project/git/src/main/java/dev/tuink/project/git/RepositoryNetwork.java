package dev.tuink.project.git;

import java.util.*;
import java.time.Instant;

/** Captured local configuration and explicit network intent; server state is never inferred from a failed process. */
public final class RepositoryNetwork {
    private RepositoryNetwork() {}
    public enum Action { FETCH("Fetch"), FETCH_ALL("Fetch all"), PUSH("Push"), PUSH_LEASE("Push · With lease"), PUSH_TAGS("Push tags"), DELETE_BRANCH("Delete remote branch"), DELETE_TAG("Delete remote tag"), PULL_FF("Pull · Fast-forward only"), PULL_MERGE("Pull · Merge"), PULL_REBASE("Pull · Rebase");
        private final String label;Action(String label){this.label=label;}public String label(){return label;}
        public boolean uploads(){return this==PUSH||this==PUSH_LEASE||this==PUSH_TAGS||this==DELETE_BRANCH||this==DELETE_TAG;}
    }
    public record Remote(String name,List<String> fetchUrls,List<String> pushUrls,boolean local,Instant fetchedAt,String fetchResult) {
        public Remote {Objects.requireNonNull(name);fetchUrls=List.copyOf(fetchUrls);pushUrls=List.copyOf(pushUrls);Objects.requireNonNull(fetchResult);}
        public String destination(boolean push){var urls=push?pushUrls:fetchUrls;return urls.isEmpty()?"No URL":urls.get(0);}
    }
    public record Catalog(RepositoryBranches.Request context,List<Remote> remotes,String version,String upstreamRemote,String upstreamRef) {
        public Catalog(RepositoryBranches.Request context,List<Remote> remotes,String version){this(context,remotes,version,"","");}
        public Catalog {Objects.requireNonNull(context);remotes=List.copyOf(remotes);Objects.requireNonNull(version);}
        public Remote remote(String name){return remotes.stream().filter(r->r.name().equals(name)).findFirst().orElse(null);}
    }
    public enum ConfigAction { ADD,EDIT,REMOVE }
    public record Change(Catalog catalog,ConfigAction action,String name,String fetchUrl,String pushUrl) implements RepositoryWrite.Request {
        public Change {Objects.requireNonNull(catalog);Objects.requireNonNull(action);Objects.requireNonNull(name);Objects.requireNonNull(fetchUrl);Objects.requireNonNull(pushUrl);}
        @Override public RepositorySnapshot.Location location(){return catalog.context().location();}
        @Override public RepositorySnapshot.Head head(){return catalog.context().head();}
        @Override public String label(){return switch(action){case ADD->"Add remote";case EDIT->"Edit remote";case REMOVE->"Remove local remote configuration";};}
        @Override public String target(){return name;}
        @Override public String toString(){return label()+" "+name;}
    }
    public record Selection(Catalog catalog,Action action,String remote,String sourceRef,String destinationRef,boolean setUpstream,List<String> tags) {
        public Selection {Objects.requireNonNull(catalog);Objects.requireNonNull(action);Objects.requireNonNull(remote);Objects.requireNonNull(sourceRef);Objects.requireNonNull(destinationRef);tags=List.copyOf(tags);}
    }
    public record RefUpdate(String source,String destination,String before,String after) {
        public RefUpdate {Objects.requireNonNull(source);Objects.requireNonNull(destination);Objects.requireNonNull(before);Objects.requireNonNull(after);}
    }
    public record Plan(Selection selection,List<RefUpdate> updates,List<String> commits,List<GitPath> paths,String localVersion,String destination,RepositoryRewrite.Plan rewrite) implements RepositoryWrite.Request {
        public Plan(Selection selection,List<RefUpdate> updates,List<String> commits,List<GitPath> paths,String localVersion,String destination){this(selection,updates,commits,paths,localVersion,destination,null);}
        public Plan {Objects.requireNonNull(selection);updates=List.copyOf(updates);commits=List.copyOf(commits);paths=List.copyOf(paths);Objects.requireNonNull(localVersion);Objects.requireNonNull(destination);}
        @Override public RepositorySnapshot.Location location(){return selection.catalog().context().location();}
        @Override public RepositorySnapshot.Head head(){return selection.catalog().context().head();}
        @Override public String label(){return selection.action().label();}
        @Override public String target(){return selection.remote().isEmpty()?"All configured remotes":selection.remote();}
        public boolean changesFiles(){return selection.action()==Action.PULL_FF||selection.action()==Action.PULL_MERGE||selection.action()==Action.PULL_REBASE;}
    }
    public enum CreationKind { CLONE,INIT }
    public record Creation(CreationKind kind,String directory,String url,String branch,boolean openAfter) implements RepositoryWrite.Request {
        public Creation {Objects.requireNonNull(kind);Objects.requireNonNull(directory);Objects.requireNonNull(url);Objects.requireNonNull(branch);}
        @Override public RepositorySnapshot.Location location(){String root=directory.endsWith("/")?directory:directory+"/";return new RepositorySnapshot.Location(root,root+".git/",root+".git/");}
        @Override public RepositorySnapshot.Head head(){return new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.UNBORN,branch,"","",0,0);}
        @Override public String label(){return kind==CreationKind.CLONE?"Clone repository":"Create repository";}
        @Override public String target(){return directory;}
        @Override public String toString(){return label()+" "+directory;}
    }
    public record Prompt(long id,String title,String message,boolean confirmation) {}
    /** A reply is transient, not a setting or a log message. The caller clears it after delivery. */
    @FunctionalInterface public interface Authentication {char[] answer(Prompt prompt) throws java.io.IOException,InterruptedException;
        default Authentication nonInteractive(){return NONE;}
        default boolean externalAnswer(long id,char[] answer){return false;}
        default void released(long id){}
        Authentication NONE=prompt->{throw new java.io.IOException("Authentication required · configure a credential helper or SSH agent, or enable interactive prompts");};
    }
    public sealed interface CatalogResult permits CatalogReady,Failure {}
    public sealed interface PlanResult permits PlanReady,Failure {}
    public record CatalogReady(Catalog catalog) implements CatalogResult {}
    public record PlanReady(Plan plan) implements PlanResult {}
    public record Failure(RepositoryService.Problem problem,String message) implements CatalogResult,PlanResult {}
    public static boolean validRemote(String name){return name!=null&&name.matches("[A-Za-z0-9][A-Za-z0-9._/-]{0,127}")&&!name.contains("..")&&!name.endsWith("/")&&!name.endsWith(".lock");}
}
