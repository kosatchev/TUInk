package dev.tuink.project.git.jvm;

import java.net.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

/** Operation-local redaction. Raw credentials and raw endpoint configuration never enter receipts. */
final class GitNetworkSecrets implements AutoCloseable {
    private final Set<String> secrets=java.util.concurrent.ConcurrentHashMap.newKeySet();
    void answer(char[] value){if(value.length>0)secrets.add(new String(value));}
    void url(String value){
        try{var uri=URI.create(value);String user=uri.getRawUserInfo();if(user!=null&&(uri.getScheme().equalsIgnoreCase("https")||uri.getScheme().equalsIgnoreCase("http"))){secret(user);for(String s:user.split(":"))secret(s);}
            String query=uri.getRawQuery();if(query!=null)for(String part:query.split("&")){int at=part.indexOf('=');if(at>=0)secret(part.substring(at+1));}
        }catch(IllegalArgumentException ignored){}
    }
    private void secret(String s){if(!s.isEmpty()){secrets.add(s);try{secrets.add(URLDecoder.decode(s,StandardCharsets.UTF_8));}catch(IllegalArgumentException ignored){}}}
    String safe(String text){String value=display(text==null?"":text);var ordered=new ArrayList<>(secrets);ordered.sort(Comparator.comparingInt(String::length).reversed());for(String s:ordered)if(!s.isEmpty())value=value.replace(s,"***");return value;}
    static String display(String text){
        return text.replaceAll("(?i)(https?://)[^\\s/@]+@","$1***@")
            .replaceAll("(?i)((?:https?|ssh|git)://[^\\s?#'\"]+)\\?[^\\s'\"]*","$1?***")
            .replaceAll("(?i)(Authorization:|Proxy-Authorization:)\\s*[^\\r\\n]*","$1 ***")
            .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]","?");
    }
    static void validateUrl(String value,boolean optional)throws java.io.IOException {
        if(optional&&value.isEmpty())return;
        if(value.isBlank()||value.length()>4096||value.charAt(0)=='-'||value.chars().anyMatch(c->c<32||c==127))throw new java.io.IOException("Enter a repository URL or local path");
        if(value.matches("[A-Za-z0-9+._-]+::.*"))throw new java.io.IOException("External Git remote-helper syntax is not supported; use HTTPS, SSH or a local repository");
        if(value.contains("://"))try{var uri=URI.create(value);String scheme=uri.getScheme().toLowerCase(Locale.ROOT);
            if(!Set.of("https","http","ssh","git","file").contains(scheme))throw new java.io.IOException("Use HTTPS, SSH, Git or a local repository");
            if(uri.getRawQuery()!=null||uri.getRawFragment()!=null||(Set.of("http","https").contains(scheme)&&uri.getRawUserInfo()!=null))throw new java.io.IOException("Keep credentials and tokens out of repository URLs; use a credential helper or authentication dialog");
        }catch(IllegalArgumentException invalid){throw new java.io.IOException("Invalid repository URL");}
    }
    @Override public void close(){secrets.clear();}
}
