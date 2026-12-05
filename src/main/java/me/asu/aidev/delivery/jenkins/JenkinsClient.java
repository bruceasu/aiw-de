package me.asu.aidev.delivery.jenkins;

import me.asu.aidev.authority.AuthorityRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

@Component
final class JenkinsClient {
    private static final String JOB_FIELDS = "name,description,buildable,property[parameterDefinitions[name]]";
    private static final String BUILD_FIELDS = "number,queueId,building,result,actions[parameters[name,value]]";
    private static final Pattern QUEUE_PATH = Pattern.compile("queue/item/([1-9][0-9]*)/?");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    static final String VERSION_PARAMETER = "RELEASE_REF";
    static final String REQUEST_PARAMETER = "AIW_OPERATION_ID";

    private final AuthorityRepository json;
    private final URI base;
    private final String authorization;
    private final String folder;
    private final String repository;
    private final String branch;
    private final String scriptPath;
    private final String gitCredentialId;
    private final String key;

    JenkinsClient(AuthorityRepository json,
            @Value("${aiwde.jenkins.url:}") String url,
            @Value("${aiwde.jenkins.username:}") String username,
            @Value("${aiwde.jenkins.api-token:}") String token,
            @Value("${aiwde.jenkins.test-folder:}") String testFolder,
            @Value("${aiwde.jenkins.repository:}") String repository,
            @Value("${aiwde.jenkins.branch:main}") String branch,
            @Value("${aiwde.jenkins.script-path:Jenkinsfile}") String scriptPath,
            @Value("${aiwde.jenkins.git-credential-id:}") String gitCredentialId) {
        this.json = json;
        this.repository = repository;
        this.branch = branch;
        this.scriptPath = scriptPath;
        this.gitCredentialId = gitCredentialId;
        if (url.isBlank()) {
            base = null;
            authorization = folder = key = "";
            return;
        }
        URI address = URI.create(url.endsWith("/") ? url : url + "/");
        boolean loopback = List.of("127.0.0.1", "localhost", "[::1]").contains(
                Objects.toString(address.getHost(), ""));
        if (address.getHost() == null || address.getUserInfo() != null || address.getQuery() != null
                || address.getFragment() != null || !address.normalize().equals(address)
                || !address.getRawPath().matches("(?:/[A-Za-z0-9._~-]+)*/")
                || !("https".equals(address.getScheme()) || ("http".equals(address.getScheme()) && loopback))) {
            throw new IllegalArgumentException("Invalid Jenkins test connection URL");
        }
        if (username.isBlank() || username.contains(":") || token.isBlank()
                || testFolder.isBlank() || repository.isBlank() || branch.isBlank() || scriptPath.isBlank()) {
            throw new IllegalArgumentException("Jenkins test folder, repository, branch and account settings are required");
        }
        if (!branch.matches("[A-Za-z0-9][A-Za-z0-9._/-]{0,199}")
                || !scriptPath.matches("[A-Za-z0-9][A-Za-z0-9._/-]{0,199}")
                || List.of(scriptPath.split("/", -1)).stream().anyMatch(s -> s.isBlank() || s.equals(".") || s.equals(".."))) {
            throw new IllegalArgumentException("Invalid Jenkins Git branch or script path");
        }
        URI git = URI.create(repository);
        if (git.getHost() == null || git.getQuery() != null || git.getFragment() != null
                || !("https".equals(git.getScheme()) && git.getUserInfo() == null
                     || "ssh".equals(git.getScheme()) && (git.getUserInfo() == null || !git.getUserInfo().contains(":")))) {
            throw new IllegalArgumentException("Use a Git HTTPS or SSH URL without embedded credentials");
        }
        var folderPath = new StringBuilder();
        for (String segment : testFolder.split("/", -1)) {
            checkName(segment);
            folderPath.append("job/").append(segment).append('/');
        }
        base = address;
        folder = folderPath.toString();
        key = AuthorityRepository.hash(base + "|" + folder);
        authorization = "Basic " + Base64.getEncoder().encodeToString((username + ":" + token).getBytes(StandardCharsets.UTF_8));
    }

    boolean enabled() { return base != null; }
    String key() { return key; }
    String folder() { return folder; }
    String repository() { return repository; }
    String branch() { return branch; }
    String scriptPath() { return scriptPath; }
    URI jobUrl(String name) { return base.resolve(job(name)); }

    static void checkName(String name) {
        if (name == null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("Invalid Jenkins Job or folder name");
    }

    Map<?, ?> jobInfo(String name) throws IOException { return get(job(name), JOB_FIELDS); }

    static boolean supportsDelivery(Map<?, ?> job) {
        var fields = new java.util.HashSet<>();
        if (job.get("property") instanceof List<?> properties) {
            for (var property : properties) {
                if (property instanceof Map<?, ?> group && group.get("parameterDefinitions") instanceof List<?> parameters) {
                    for (var item : parameters) if (item instanceof Map<?, ?> parameter) fields.add(parameter.get("name"));
                }
            }
        }
        return fields.contains(VERSION_PARAMETER) && fields.contains(REQUEST_PARAMETER);
    }

    Response create(String name, String marker) throws IOException {
        return send(folder + "createItem?name=" + form(name), "application/xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <flow-definition>
                  <description>%s</description>
                  <properties><hudson.model.ParametersDefinitionProperty><parameterDefinitions>
                    <hudson.model.StringParameterDefinition><name>%s</name><defaultValue></defaultValue>
                    </hudson.model.StringParameterDefinition>
                    <hudson.model.StringParameterDefinition><name>%s</name><defaultValue></defaultValue>
                    </hudson.model.StringParameterDefinition>
                  </parameterDefinitions></hudson.model.ParametersDefinitionProperty></properties>
                  <definition class="org.jenkinsci.plugins.workflow.cps.CpsScmFlowDefinition">
                    <scm class="hudson.plugins.git.GitSCM">
                      <configVersion>2</configVersion>
                      <userRemoteConfigs><hudson.plugins.git.UserRemoteConfig><url>%s</url>%s</hudson.plugins.git.UserRemoteConfig></userRemoteConfigs>
                      <branches><hudson.plugins.git.BranchSpec><name>refs/heads/%s</name></hudson.plugins.git.BranchSpec></branches>
                    </scm>
                    <scriptPath>%s</scriptPath><lightweight>true</lightweight>
                  </definition>
                  <triggers/><disabled>false</disabled>
                </flow-definition>
                """.formatted(xml(marker), VERSION_PARAMETER, REQUEST_PARAMETER, xml(repository),
                        gitCredentialId.isBlank() ? "" : "<credentialsId>" + xml(gitCredentialId) + "</credentialsId>",
                        xml(branch), xml(scriptPath)));
    }

    Response trigger(String name, String revision, String operationId) throws IOException {
        return send(job(name) + "buildWithParameters", "application/x-www-form-urlencoded",
                VERSION_PARAMETER + "=" + form(revision) + "&" + REQUEST_PARAMETER + "=" + form(operationId));
    }

    Long queueId(Response response) {
        if ((response.status() != 201 && response.status() != 303) || response.location() == null) return null;
        try {
            URI destination = base.resolve(response.location());
            if (!destination.normalize().equals(destination)) return null;
            URI relative = base.relativize(destination);
            if (relative.isAbsolute() || relative.getQuery() != null || relative.getFragment() != null) return null;
            var match = QUEUE_PATH.matcher(relative.getRawPath());
            return match.matches() ? Long.parseLong(match.group(1)) : null;
        } catch (IllegalArgumentException invalidReceipt) {
            return null;
        }
    }

    Map<?, ?> queue(long id) throws IOException {
        return get("queue/item/" + id + "/", "id,task[url],cancelled,executable[number,url]");
    }

    boolean matchesJob(Object url, String name) {
        return url instanceof String value && jobUrl(name).toString().equals(value);
    }

    Map<?, ?> build(String name, long number) throws IOException {
        return get(job(name) + number + "/", BUILD_FIELDS);
    }

    Long findBuild(String name, long queue) throws IOException {
        Map<?, ?> recent = get(job(name), "builds[number,queueId]{0,30}");
        if (recent != null && recent.get("builds") instanceof List<?> builds) {
            for (var item : builds) {
                if (item instanceof Map<?, ?> build && number(build.get("queueId")) == queue) {
                    long match = number(build.get("number"));
                    if (match > 0) return match;
                }
            }
        }
        return null;
    }

    boolean matchesOperation(Map<?, ?> build, String revision, String operationId) {
        boolean matchedRevision = false;
        boolean matchedOperation = false;
        if (build.get("actions") instanceof List<?> actions) {
            for (var action : actions) {
                if (action instanceof Map<?, ?> group && group.get("parameters") instanceof List<?> parameters) {
                    for (var item : parameters) {
                        if (item instanceof Map<?, ?> parameter) {
                            matchedRevision |= VERSION_PARAMETER.equals(parameter.get("name")) && revision.equals(parameter.get("value"));
                            matchedOperation |= REQUEST_PARAMETER.equals(parameter.get("name")) && operationId.equals(parameter.get("value"));
                        }
                    }
                }
            }
        }
        return matchedRevision && matchedOperation;
    }

    private String job(String name) { checkName(name); return folder + "job/" + name + "/"; }
    private static String form(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String xml(String value) { return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }
    static long number(Object value) { return value instanceof Number n ? n.longValue() : -1; }

    private Map<?, ?> get(String path, String tree) throws IOException {
        Response response = send(path + "api/json?tree=" + form(tree), null, null);
        if (response.status() == 404) return null;
        if (response.status() != 200) throw new IOException("Jenkins read failed");
        try {
            return json.decodeComplete(response.body(), Map.class);
        } catch (IllegalArgumentException invalidJson) {
            throw new IOException("Invalid Jenkins response");
        }
    }

    private Response send(String path, String type, String body) throws IOException {
        var connection = (HttpURLConnection) base.resolve(path).toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(5000);
            connection.setRequestProperty("Authorization", authorization);
            connection.setRequestProperty("Accept", "application/json");
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", type + "; charset=UTF-8");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (var output = connection.getOutputStream()) { output.write(bytes); }
            }
            int status = connection.getResponseCode();
            String content = null;
            if (body == null && status == 200) {
                try (var input = connection.getInputStream()) {
                    byte[] bytes = input.readNBytes(262145);
                    if (bytes.length > 262144) throw new IOException("Jenkins response is too large");
                    content = new String(bytes, StandardCharsets.UTF_8);
                }
            }
            return new Response(status, connection.getHeaderField("Location"), content);
        } finally {
            connection.disconnect();
        }
    }

    record Response(int status, String location, String body) {}
}
