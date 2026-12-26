package com.chaflow.server.config;

/** Centralized server runtime configuration. */
public final class ServerConfig {
    private ServerConfig(){}
    public static int port(){
        int value=Integer.parseInt(System.getenv().getOrDefault("CHAFLOW_PORT","5050"));
        if(value<1||value>65535) throw new IllegalArgumentException("CHAFLOW_PORT must be between 1 and 65535.");
        return value;
    }
    /** TURN relay handed to signed-in clients; empty unless all three variables are set. */
    public static java.util.Map<String,Object> iceConfig(){
        String urls=System.getenv().getOrDefault("CHAFLOW_TURN_URLS","").trim();
        String user=System.getenv().getOrDefault("CHAFLOW_TURN_USERNAME","").trim();
        String password=System.getenv().getOrDefault("CHAFLOW_TURN_PASSWORD","").trim();
        if(urls.isEmpty()||user.isEmpty()||password.isEmpty()) return java.util.Map.of();
        return java.util.Map.of("turnUrls",urls,"username",user,"password",password);
    }
}
