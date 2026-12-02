package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuiframe.widget.DropDown;
import dev.tuiframe.widget.ListView;
import dev.tuiframe.widget.TextField;
import dev.tuiframe.widget.TextArea;
import dev.tuink.tui.GitDialogs.Target;
import java.util.List;

/** Operation data is allocated only for its dialog kind; controls and focus belong to the dialog shell. */
final class GitDialogDrafts {
    private GitDialogDrafts() {}
    sealed interface Draft permits Commit, Identity, Refs, Write, Stage, Batch, Comparison, Filters, Network, Remote, Creation, Authentication, Merge, Stash, Rewrite, Recovery, Local, Advanced {
        default void edited() {}
        default TextField field(Target target) { return null; }
        default TextArea description() { return null; }
    }

    static final class Commit implements Draft {
        final TextField summary = new TextField();
        final TextField signingKey = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case SUMMARY -> summary;
                case EMAIL -> signingKey;
                default -> null;
            };
        }
        final TextArea messageBody = new TextArea();
        @Override public TextArea description() { return messageBody; }
        RepositoryCommit.Mode mode = RepositoryCommit.Mode.NORMAL;
        RepositoryRefs.Target target;
        RepositoryInspect.Details details;
        String seeded = "";
        RepositoryCommit.Preview preview;
    }

    static final class Identity implements Draft {
        final TextField authorName = new TextField();
        final TextField authorEmail = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> authorName;
                case EMAIL -> authorEmail;
                default -> null;
            };
        }
        RepositoryIdentity.Snapshot snapshot;
    }

    static final class Refs implements Draft {
        final TextField refName = new TextField();
        final TextField signingKey = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> refName;
                case EMAIL -> signingKey;
                default -> null;
            };
        }
        final TextArea annotation = new TextArea();
        @Override public TextArea description() { return annotation; }
        RepositoryRefs.Preview preview;
        RepositoryRefs.Action action;
        RepositoryRefs.Change pending;
        List<RepositoryRefs.Target> upstreams = List.of();
        boolean force;
        boolean switchAfter;
    }

    static final class Write implements Draft {
        RepositoryWrite.Request request;
        List<String> confirmation = List.of();
    }

    static final class Stage implements Draft {
        RepositoryStage.Request request;
    }

    static final class Batch implements Draft {
        RepositoryStage.Batch request;
    }

    static final class Comparison implements Draft {
        final TextField beforeRef = new TextField();
        final TextField afterRef = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> beforeRef;
                case EMAIL -> afterRef;
                default -> null;
            };
        }
        RepositoryBranches.Request context;
        RepositoryRefs.Target before;
        RepositoryRefs.Target after;
    }

    static final class Filters implements Draft {
        final TextField text = new TextField();
        final TextField author = new TextField();
        final TextField since = new TextField();
        final TextField until = new TextField();
        final TextField path = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case SUMMARY -> text;
                case NAME -> author;
                case SINCE -> since;
                case UNTIL -> until;
                case PATH -> path;
                default -> null;
            };
        }
        java.util.function.Consumer<RepositoryHistory.Filters> accept;
    }

    static final class Network implements Draft {
        final TextField sourceRef = new TextField();
        final TextField destinationRef = new TextField();
        final TextField tag = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> sourceRef;
                case EMAIL -> destinationRef;
                case PATH -> tag;
                default -> null;
            };
        }
        @Override public void edited() { plan = null; }
        RepositoryNetwork.Catalog catalog;
        RepositoryNetwork.Action action;
        RepositoryNetwork.Plan plan;
        boolean upstream;
        boolean allTags;
        boolean tagsLimited;
        String chosenTag = "";
        List<String> availableTags = List.of();
    }

    static final class Remote implements Draft {
        final TextField remoteName = new TextField();
        final TextField fetchUrl = new TextField();
        final TextField pushUrl = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> remoteName;
                case SUMMARY -> fetchUrl;
                case EMAIL -> pushUrl;
                default -> null;
            };
        }
        RepositoryNetwork.Catalog catalog;
        RepositoryNetwork.ConfigAction action;
    }
    static final class Creation implements Draft {
        final TextField initialBranch = new TextField();
        final TextField url = new TextField();
        final TextField directory = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> initialBranch;
                case SUMMARY -> url;
                case PATH -> directory;
                default -> null;
            };
        }
        RepositoryNetwork.CreationKind kind;
        boolean openAfter = true;
    }
    static final class Authentication implements Draft {
        final TextField response = new TextField().secret(true);
        @Override public TextField field(Target target) {
            return switch (target) {
                case SECRET -> response;
                default -> null;
            };
        }
        RepositoryNetwork.Prompt prompt;
        ListView.WrappedText text;
    }

    static final class Merge implements Draft {
        final TextField sourceRef = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> sourceRef;
                default -> null;
            };
        }
        @Override public void edited() { plan = null; }
        RepositoryMerge.State state;
        RepositoryMerge.Plan plan;
    }

    static final class Stash implements Draft {
        final TextField branchName = new TextField();
        final TextField message = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> branchName;
                case SUMMARY -> message;
                default -> null;
            };
        }
        @Override public void edited() { if (plan != null) { plan.close(); plan = null; } }
        RepositoryStash.Catalog catalog;
        RepositoryStash.Entry entry;
        RepositoryStash.Action action;
        RepositoryStash.Plan plan;
        GitPath file;
        boolean untracked;
        boolean keepIndex;
        boolean restoreIndex;
    }

    static final class Rewrite implements Draft {
        final TextField sourceRef = new TextField();
        final TextField ontoRef = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> sourceRef;
                case EMAIL -> ontoRef;
                default -> null;
            };
        }
        final TextArea commitMessage = new TextArea();
        @Override public TextArea description() { return commitMessage; }
        @Override public void edited() { plan = null; }
        RepositoryRewrite.Mode mode;
        RepositoryMerge.Action control;
        RepositoryMerge.State before;
        RepositoryRewrite.Draft draft;
        RepositoryRewrite.Plan plan;
        List<RepositoryRewrite.Step> steps = List.of();
        RepositoryBranches.Request context;
        boolean flatten;
        boolean messageEditable = true;
        GitDialogs.Target focus;
    }

    static final class Recovery implements Draft {
        final TextField sourceRef = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> sourceRef;
                default -> null;
            };
        }
        @Override public void edited() { plan = null; }
        boolean reflog;
        RepositoryBranches.Request context;
        RepositoryRecovery.Plan plan;
    }

    static final class Local implements Draft {
        final TextField source = new TextField();
        final TextField destination = new TextField();
        final TextField detail = new TextField();
        final TextField file = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> source;
                case EMAIL -> destination;
                case SUMMARY -> detail;
                case PATH -> file;
                default -> null;
            };
        }
        @Override public void edited() { if (draft != null) draft.edited(); }
        GitLocalToolsWorkflow.Draft draft;
    }

    static final class Advanced implements Draft {
        final TextField subject = new TextField();
        final TextField through = new TextField();
        final TextField query = new TextField();
        final TextField path = new TextField();
        final TextField workLimit = new TextField();
        final TextField resultLimit = new TextField();
        @Override public TextField field(Target target) {
            return switch (target) {
                case NAME -> subject;
                case EMAIL -> through;
                case SUMMARY -> query;
                case PATH -> path;
                case SINCE -> workLimit;
                case UNTIL -> resultLimit;
                default -> null;
            };
        }
        @Override public void edited() { if (draft != null) draft.edited(); }
        GitAdvancedWorkflow.Draft draft;
        DropDown<String> extraPicker;
    }

    static Draft create(GitDialogs.Mode mode) {
        return switch (mode) {
            case COMMIT -> new Commit();
            case IDENTITY -> new Identity();
            case REFS, REF_DIRTY -> new Refs();
            case WRITE, WRITE_DIRTY -> new Write();
            case DIRTY -> new Stage();
            case BATCH -> new Batch();
            case COMPARE -> new Comparison();
            case FILTERS -> new Filters();
            case NETWORK -> new Network();
            case REMOTE -> new Remote();
            case CREATE -> new Creation();
            case AUTH -> new Authentication();
            case MERGE -> new Merge();
            case STASH -> new Stash();
            case REWRITE -> new Rewrite();
            case RECOVERY -> new Recovery();
            case LOCAL_TOOLS -> new Local();
            case ADVANCED -> new Advanced();
        };
    }
}
