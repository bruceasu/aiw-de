package me.asu.aidev.software;

import java.util.*;
import me.asu.aidev.authority.*;
import me.asu.aidev.goal.domain.GoalData.Content;
import me.asu.aidev.goal.application.GoalAttachments;
import me.asu.aidev.goal.jdbc.GoalRepository;
import me.asu.aidev.questions.QuestionContract;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Explicit secretary input enters the ordinary wish pool; it never starts work. */
@Service
public class GoalProposals {
    private static final int FILE_LIMIT=2*1024*1024;
    private static final int CHUNK_LIMIT=20*1024;
    public record Chunk(String digest,int file,int part,byte[] data) {
        public Chunk {
            me.asu.aidev.execution.guard.GuardContract.hash(digest);
            if(file<0||file>=5||part<0||part>=103||data==null||data.length<1||data.length>CHUNK_LIMIT)
                throw new IllegalArgumentException("Invalid upload part.");
        }
    }
    private record UploadKey(String owner,String worker,String request) {}
    private record Part(int file,int part) {}
    private static class Upload {
        final String digest;
        final long expires=System.currentTimeMillis()+600_000;
        final Map<Part,byte[]> parts=new HashMap<>();
        int size;
        Upload(String digest){this.digest=digest;}
    }
    private final Map<UploadKey,Upload> uploads=new HashMap<>();
    public record FileSpec(String filename,int size,String sha256) {
        public FileSpec {
            if(filename==null||filename.isBlank()||filename.length()>256
                    ||filename.equals(".")||filename.equals("..")||filename.matches("(?s).*[\\\\/].*")
                    ||filename.codePoints().anyMatch(Character::isISOControl)||size<1||size>FILE_LIMIT)
                throw new IllegalArgumentException("Invalid attachment name or size.");
            me.asu.aidev.execution.guard.GuardContract.hash(sha256);
        }
    }
    public record Projection(String selectedGoal,String necessaryContext,String acceptance,List<FileSpec> attachments) {
        public Projection(String selectedGoal,String necessaryContext,String acceptance) {
            this(selectedGoal,necessaryContext,acceptance,null);
        }
        public Projection {
            if(selectedGoal==null||selectedGoal.isBlank())throw new IllegalArgumentException("Selected goal required");
            selectedGoal=bounded(selectedGoal);necessaryContext=bounded(necessaryContext);acceptance=bounded(acceptance);
            attachments=attachments==null?List.of():List.copyOf(attachments);
            if(attachments.size()>5||attachments.stream().mapToLong(FileSpec::size).sum()>FILE_LIMIT)
                throw new IllegalArgumentException("Select up to five attachments, with a combined limit of 2 MiB.");
        }
        private static String bounded(String value) {
            String text=Objects.toString(value,"");
            if(text.length()>8000||text.indexOf(0)>=0)throw new IllegalArgumentException("Selected projection limit");
            return text;
        }
    }
    public record Proposal(String requestId,String projectionJson,String digest) {
        public Proposal {
            QuestionContract.uuid(requestId);
            if(projectionJson==null||projectionJson.length()>28000)throw new IllegalArgumentException("Selected envelope limit");
            me.asu.aidev.execution.guard.GuardContract.hash(digest);
        }
    }
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;
    private final ActionAdmissionService admission;
    private final GoalRepository wishes;
    private final GoalAttachments attachments;
    public GoalProposals(AuthorityRepository repo,AuthorityBoundary boundary,ActionAdmissionService admission,GoalRepository wishes,GoalAttachments attachments) {
        this.repo=repo;this.boundary=boundary;this.admission=admission;this.wishes=wishes;this.attachments=attachments;
    }
    private void machine(AuthorityBoundary.Principal principal,String boot) {
        admission.enabled(principal);
        if(!boundary.processBoot(principal.worker(),boot))throw new SecurityException("Current personal process required");
    }
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=60_000)
    public synchronized void expireUploads() {
        long now=System.currentTimeMillis();
        uploads.values().removeIf(upload->upload.expires<=now);
    }
    @Transactional public Map<String,Boolean> chunk(AuthorityBoundary.Principal principal,String boot,String request,Chunk input) {
        QuestionContract.uuid(request);
        if(input==null)throw new IllegalArgumentException("Upload part required.");
        boundary.lock();machine(principal,boot);
        if(repo.jdbc().queryForObject("SELECT COUNT(*) FROM selected_goal_proposal WHERE owner_id=? AND request_id=?",
                Long.class,principal.owner(),request)!=0)throw new IllegalStateException("The wish already has a receipt.");
        putChunk(new UploadKey(principal.owner(),principal.worker(),request),input);
        return Map.of("received",true);
    }
    private synchronized void putChunk(UploadKey key,Chunk input) {
        expireUploads();
        var upload=uploads.get(key);
        if(upload==null) {
            if(uploads.size()>=8||uploads.keySet().stream().filter(k->k.owner().equals(key.owner())).count()>=2)
                throw new IllegalStateException("Too many incomplete uploads. Retry the original request or wait for its expiry.");
            upload=new Upload(input.digest());uploads.put(key,upload);
        }
        if(!upload.digest.equals(input.digest()))throw new IllegalStateException("Attachment manifest changed.");
        var part=new Part(input.file(),input.part());
        byte[] previous=upload.parts.get(part);
        if(previous!=null) {
            if(!Arrays.equals(previous,input.data()))throw new IllegalStateException("Upload part changed.");
            return;
        }
        if(upload.size+input.data().length>FILE_LIMIT)throw new IllegalArgumentException("Selected attachments are too large.");
        upload.parts.put(part,input.data());upload.size+=input.data().length;
    }
    private synchronized List<byte[]> confirmedFiles(UploadKey key,String digest,List<FileSpec> selected) {
        expireUploads();
        var upload=uploads.get(key);
        if(selected.isEmpty())return List.of();
        int count=selected.stream().mapToInt(file->(file.size()+CHUNK_LIMIT-1)/CHUNK_LIMIT).sum();
        if(upload==null||!upload.digest.equals(digest)||upload.parts.size()!=count)
            throw new IllegalStateException("The exact attachment upload is incomplete.");
        var result=new ArrayList<byte[]>();
        for(int index=0;index<selected.size();index++) {
            FileSpec file=selected.get(index);
            byte[] bytes=new byte[file.size()];
            for(int offset=0;offset<bytes.length;offset+=CHUNK_LIMIT) {
                var part=upload.parts.get(new Part(index,offset/CHUNK_LIMIT));
                if(part==null||part.length!=Math.min(CHUNK_LIMIT,bytes.length-offset))
                    throw new IllegalStateException("The exact attachment upload is incomplete.");
                System.arraycopy(part,0,bytes,offset,part.length);
            }
            if(!file.sha256().equals(GoalAttachments.hash(bytes)))throw new IllegalArgumentException("Selected attachment changed after confirmation.");
            result.add(bytes);
        }
        return result;
    }
    private synchronized void clearUpload(UploadKey key) { uploads.remove(key); }
    @Transactional public Object submit(AuthorityBoundary.Principal principal,String boot,Proposal input) {
        boundary.lock();machine(principal,boot);
        String digest=AuthorityRepository.hash(input.projectionJson());
        if(!digest.equals(input.digest()))throw new IllegalArgumentException("Exact raw selected projection required");
        var projection=repo.decode(input.projectionJson(),Projection.class);
        var old=repo.jdbc().queryForList("SELECT * FROM selected_goal_proposal WHERE owner_id=? AND request_id=?",principal.owner(),input.requestId());
        if(!old.isEmpty()) {
            var row=old.getFirst();
            if(!principal.worker().equals(row.get("worker_id"))||!input.projectionJson().equals(row.get("projection_json"))||!digest.equals(row.get("digest")))
                throw new IllegalStateException("GOAL_PROPOSAL_CONFLICT");
            return repo.decode((String)row.get("receipt_json"),Map.class);
        }
        var key=new UploadKey(principal.owner(),principal.worker(),input.requestId());
        var files=confirmedFiles(key,digest,projection.attachments());
        String body=projection.selectedGoal()+"\n\nContext:\n"+projection.necessaryContext()+"\n\nAcceptance:\n"+projection.acceptance();
        if(body.length()>16000)throw new IllegalArgumentException("The selected requirement exceeds the wish pool's 16000-character limit. Shorten it before submitting.");
        String actor=repo.jdbc().queryForObject("SELECT actor FROM authority_owner WHERE id=?",String.class,principal.owner());
        var draft=wishes.create(actor);
        String title=projection.selectedGoal().strip().lines().findFirst().orElse("Wish");
        draft=wishes.save(draft,title.substring(0,Math.min(160,title.length())),
            new Content(body,"Confirm scope and acceptance before generating a workflow","openai",List.of(),List.of()),false,false);
        for(int index=0;index<files.size();index++) {
            attachments.upload(draft.id(),actor,draft.revision()+index,projection.attachments().get(index).filename(),files.get(index));
        }
        var receipt=Map.of("requestId",input.requestId(),"state","RECORDED","ownerId",principal.owner(),"agentId",principal.worker(),
            "digest",digest,"platformInstanceId",boundary.instance(),"goalId",draft.id(),"path","/ui/discussions/goal?goal="+draft.id(),
            "attachments",projection.attachments());
        repo.jdbc().update("INSERT INTO selected_goal_proposal(owner_id,request_id,worker_id,projection_json,digest,instance_id,generation,worker_boot,platform_boot,receipt_json,goal_id) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            principal.owner(),input.requestId(),principal.worker(),input.projectionJson(),digest,boundary.instance(),principal.generation(),boot,boundary.boot(),repo.encode(receipt),draft.id());
        clearUpload(key);
        return receipt;
    }
    @Transactional(readOnly=true) public Map<?,?> receipt(AuthorityBoundary.Principal principal,String boot,String id) {
        machine(principal,boot);QuestionContract.uuid(id);
        var row=repo.jdbc().queryForMap("SELECT receipt_json FROM selected_goal_proposal WHERE owner_id=? AND request_id=? AND worker_id=?",principal.owner(),id,principal.worker());
        return repo.decode((String)row.get("receipt_json"),Map.class);
    }
}
