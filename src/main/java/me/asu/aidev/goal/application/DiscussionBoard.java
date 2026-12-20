package me.asu.aidev.goal.application;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import me.asu.aidev.goal.application.GoalImages.Image;
import me.asu.aidev.authority.AuthorityBoundary;
import me.asu.aidev.authority.AuthorityRepository;
import me.asu.aidev.goal.domain.GoalData.Draft;
import me.asu.aidev.goal.jdbc.GoalRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Plane-owned topics and replies, scoped to the operator who owns the discussion. */
@Service
public class DiscussionBoard {
    public record Topic(String id,String wishId,String title,boolean closed,long updatedMs) {}
    public record Post(String id,String role,String body,long createdMs,int imageCount) {}
    public record Clarification(String questionId,String answerId,String secretaryId,String delegationId) {}
    public record Detail(Topic topic,List<Post> posts,Clarification clarification) {}
    public record SecretaryWork(String threadId,String title,String question,String delegationId) {}
    public record WishQuestion(String questionId,String question,String answer,List<Image> answerImages) {}
    private final AuthorityRepository repo;
    private final AuthorityBoundary boundary;

    public DiscussionBoard(AuthorityRepository repo,AuthorityBoundary boundary) { this.repo=repo;this.boundary=boundary; }

    public List<Topic> search(String actor,String query,String wish,int page) {
        if(page<0||page>1000||query.length()>160)throw new IllegalArgumentException("Invalid discussion search.");
        String match="%"+query.strip().replace("!","!!").replace("%","!%").replace("_","!_")+"%";
        return repo.jdbc().query("""
            SELECT t.* FROM discussion_thread t WHERE t.actor=? AND (?='' OR t.wish_id=?)
             AND NOT EXISTS (SELECT 1 FROM issue i WHERE i.thread_id=t.id)
             AND (LOWER(t.title) LIKE LOWER(?) ESCAPE '!' OR EXISTS (
                 SELECT 1 FROM discussion_post p WHERE p.thread_id=t.id AND LOWER(p.body) LIKE LOWER(?) ESCAPE '!'))
             ORDER BY t.updated_ms DESC,t.id LIMIT 26 OFFSET ?
            """,this::topic,actor,wish,wish,match,match,25*page);
    }

    public Detail detail(String actor,String id) {
        var topic=find(actor,id);
        return read(topic);
    }

    private Detail read(Topic topic) {
        return new Detail(topic,repo.jdbc().query("""
            SELECT id,author_role,body,created_ms,image_count FROM discussion_post WHERE thread_id=?
             ORDER BY created_ms,id
            """,(rs,n)->new Post(rs.getString(1),rs.getString(2),rs.getString(3),rs.getLong(4),rs.getInt(5)),topic.id()),clarification(topic.id()));
    }

    public List<Image> postImages(String actor,String thread,String post) {
        var images=repo.jdbc().queryForList("""
            SELECT p.images_json FROM discussion_post p JOIN discussion_thread t ON t.id=p.thread_id
             WHERE t.actor=? AND t.id=? AND p.id=?
            """,String.class,actor,thread,post);
        return storedImages(images.stream().findFirst().orElseThrow(NoSuchElementException::new));
    }

    public List<Image> secretaryPostImages(AuthorityBoundary.Principal principal,String thread,String post) {
        String actor=secretaryActor(principal);
        requireStandaloneTopic(actor,thread);
        return postImages(actor,thread,post);
    }

    @Transactional public Topic create(String actor,String title,String body) {
        return create(actor,title,body,List.of());
    }
    @Transactional public Topic create(String actor,String title,String body,List<Image> images) {
        String id=UUID.randomUUID().toString();
        repo.jdbc().update("INSERT INTO discussion_thread(id,actor,title,updated_ms) VALUES(?,?,?,?)",
                id,actor,text(title,160),System.currentTimeMillis());
        add(actor,id,UUID.randomUUID().toString(),"USER",body,GoalImages.checked(images));
        return find(actor,id);
    }

    @Transactional public void createIssueThread(String actor,String id,String title,String body) {
        repo.jdbc().update("INSERT INTO discussion_thread(id,actor,title,updated_ms) VALUES(?,?,?,?)",
                id,actor,text(title,160),System.currentTimeMillis());
        add(actor,id,id,"USER",body,List.of());
    }

    @Transactional public void issueAgentReply(String actor,String id,String body) {
        if(!add(actor,id,UUID.randomUUID().toString(),"SECRETARY",body,List.of()))
            throw new IllegalStateException("This discussion is closed.");
    }

    @Transactional public void reply(String actor,String id,String body) {
        reply(actor,id,body,List.of());
    }
    @Transactional public void reply(String actor,String id,String body,List<Image> images) {
        if(!add(actor,id,UUID.randomUUID().toString(),"USER",body,GoalImages.checked(images))) {
            find(actor,id);
            throw new IllegalStateException("This discussion is closed.");
        }
    }

    private void requireStandaloneTopic(String actor,String id) {
        find(actor,id);
        if(!repo.jdbc().queryForList("SELECT thread_id FROM issue WHERE thread_id=?",String.class,id).isEmpty())
            throw new IllegalStateException("Manage this discussion from its Issue.");
    }

    @Transactional public void close(String actor,String id) {
        requireStandaloneTopic(actor,id);
        if(repo.jdbc().update("UPDATE discussion_thread SET closed=TRUE,updated_ms=? WHERE actor=? AND id=? AND closed=FALSE",
                System.currentTimeMillis(),actor,id)==0)find(actor,id);
    }

    @Transactional public void delete(String actor,String id) {
        requireStandaloneTopic(actor,id);
        if(repo.jdbc().update("UPDATE discussion_thread SET updated_ms=updated_ms WHERE actor=? AND id=?",actor,id)!=1)
            throw new NoSuchElementException();
        repo.jdbc().update("DELETE FROM discussion_clarification WHERE thread_id=?",id);
        repo.jdbc().update("DELETE FROM discussion_post WHERE thread_id=?",id);
        repo.jdbc().update("DELETE FROM discussion_thread WHERE actor=? AND id=?",actor,id);
    }

    @Transactional public void delegate(String actor,String id,String question) {
        var active=repo.jdbc().queryForList("""
            SELECT i.worker_id FROM authority_identity i JOIN authority_owner o ON o.id=i.owner_id
             WHERE o.actor=? AND i.identity_kind='AGENT' AND i.approval_state='APPROVED' AND i.enabled_boot=?
            """,String.class,actor,boundary.boot());
        if(active.size()!=1)throw new IllegalStateException("Enable exactly one paired secretary in Agent management.");
        lockOpen(actor,id);
        requirePending(id,question);
        repo.jdbc().update("""
            UPDATE discussion_clarification SET secretary_id=?,delegation_id=?
             WHERE thread_id=? AND question_id=? AND delegation_id IS NULL
            """,active.getFirst(),UUID.randomUUID().toString(),id,question);
    }

    @Transactional public void withdraw(String actor,String id,String question) {
        lockOpen(actor,id);
        requirePending(id,question);
        repo.jdbc().update("""
            UPDATE discussion_clarification SET secretary_id=NULL,delegation_id=NULL WHERE thread_id=? AND question_id=?
            """,id,question);
    }

    @Transactional public void answer(String actor,String id,String question,String body) {
        answer(actor,id,question,body,List.of());
    }
    @Transactional public void answer(String actor,String id,String question,String body,List<Image> images) {
        lockOpen(actor,id);
        requirePending(id,question);
        recordAnswer(actor,id,question,UUID.randomUUID().toString(),"USER",body,GoalImages.checked(images));
    }

    public List<SecretaryWork> secretaryTopics(AuthorityBoundary.Principal principal) {
        return repo.jdbc().query("""
            SELECT t.id,t.title,p.body,c.delegation_id FROM discussion_thread t
              JOIN discussion_clarification c ON c.thread_id=t.id
              JOIN discussion_post p ON p.thread_id=c.thread_id AND p.id=c.question_id
             WHERE t.actor=? AND c.secretary_id=? AND t.closed=FALSE AND c.answer_id IS NULL
             ORDER BY t.updated_ms DESC,t.id LIMIT 50
            """,(rs,n)->new SecretaryWork(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)),
                secretaryActor(principal),principal.worker());
    }

    public List<Topic> secretaryBrowse(AuthorityBoundary.Principal principal,String query,int page) {
        return search(secretaryActor(principal),query,"",page);
    }

    public Detail secretaryDetail(AuthorityBoundary.Principal principal,String id) {
        String actor=secretaryActor(principal);
        requireStandaloneTopic(actor,id);
        var detail=detail(actor,id);
        var item=detail.clarification();
        if(item==null||principal.worker().equals(item.secretaryId()))return detail;
        return new Detail(detail.topic(),detail.posts(),new Clarification(item.questionId(),item.answerId(),null,null));
    }

    @Transactional public void secretaryReply(AuthorityBoundary.Principal principal,String id,UUID delegation,UUID requestId,String body) {
        secretaryReply(principal,id,delegation,requestId,body,List.of());
    }
    @Transactional public void secretaryReply(AuthorityBoundary.Principal principal,String id,UUID delegation,UUID requestId,String body,List<Image> images) {
        images=GoalImages.checked(images);
        String actor=secretaryActor(principal);
        if(delegation==null||requestId==null)throw new IllegalArgumentException("Missing reply request ID.");
        lockOpen(actor,id);
        var item=clarification(id);
        if(item==null||!principal.worker().equals(item.secretaryId())||!delegation.toString().equals(item.delegationId()))
            throw new NoSuchElementException();
        String answerId="secretary-"+delegation+"-"+requestId;
        if(answerId.equals(item.answerId())) {
            requireSameAnswer(id,answerId,body,images);
            return;
        }
        requirePending(id,item.questionId());
        recordAnswer(actor,id,item.questionId(),answerId,"SECRETARY",body,images);
    }

    private void requireSameAnswer(String thread,String post,String body,List<Image> images) {
        var saved=repo.jdbc().queryForMap("SELECT body,images_json FROM discussion_post WHERE thread_id=? AND id=?",thread,post);
        if(!message(body,4000,images).equals(saved.get("body"))||!images.equals(storedImages((String)saved.get("images_json"))))
            throw new IllegalArgumentException("The reply request already has a different answer.");
    }
    private List<Image> storedImages(String json) {
        return json==null?List.of():List.of(repo.decode(json,Image[].class));
    }
    private void recordAnswer(String actor,String id,String question,String post,String role,String body,List<Image> images) {
        add(actor,id,post,role,message(body,4000,images),images);
        repo.jdbc().update("UPDATE discussion_clarification SET answer_id=? WHERE thread_id=? AND question_id=?",
                post,id,question);
    }

    private void lockOpen(String actor,String id) {
        if(!lockOpenIfAvailable(actor,id))throw new IllegalStateException("Discussion is unavailable or closed.");
    }

    private boolean lockOpenIfAvailable(String actor,String id) {
        return repo.jdbc().update("UPDATE discussion_thread SET updated_ms=updated_ms WHERE actor=? AND id=? AND closed=FALSE",
                actor,id)==1;
    }

    private Clarification clarification(String id) {
        return repo.jdbc().query("""
            SELECT c.question_id,c.answer_id,c.secretary_id,c.delegation_id FROM discussion_clarification c
              JOIN discussion_post p ON p.thread_id=c.thread_id AND p.id=c.question_id
             WHERE c.thread_id=? ORDER BY p.created_ms DESC,p.id DESC LIMIT 1
            """,(rs,n)->new Clarification(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)),id)
                .stream().findFirst().orElse(null);
    }

    private void requirePending(String id,String question) {
        var item=clarification(id);
        if(item==null||!item.questionId().equals(question)||item.answerId()!=null)
            throw new IllegalStateException("The clarification changed. Reload the discussion.");
    }

    private String secretaryActor(AuthorityBoundary.Principal principal) {
        if(principal==null||!principal.enabled())throw new SecurityException("An enabled secretary is required.");
        return repo.actor(principal.owner());
    }

    public WishQuestion wishQuestion(Draft wish) {
        String question="manager-"+wish.revision();
        return repo.jdbc().query("""
            SELECT q.id,q.body,a.body,a.images_json FROM discussion_thread t
              JOIN discussion_clarification c ON c.thread_id=t.id
              JOIN discussion_post q ON q.thread_id=c.thread_id AND q.id=c.question_id
              LEFT JOIN discussion_post a ON a.thread_id=c.thread_id AND a.id=c.answer_id
             WHERE t.actor=? AND t.wish_id=? AND t.closed=FALSE AND (q.id=? OR q.id LIKE ?)
             ORDER BY q.created_ms DESC,q.id DESC LIMIT 1
            """,(rs,n)->new WishQuestion(rs.getString(1),rs.getString(2),rs.getString(3),storedImages(rs.getString(4))),
            wish.actor(),wish.id(),question,question+"-%").stream().findFirst().orElse(null);
    }

    @Transactional public void answerWish(Draft wish,String question,String body) {
        answerWish(wish,question,body,List.of());
    }
    @Transactional public void answerWish(Draft wish,String question,String body,List<Image> images) {
        String thread=wishTopics(wish.actor(),wish.id()).stream().findFirst().orElseThrow();
        answer(wish.actor(),thread,question,body,images);
    }

    @Transactional public void answerSecretaryWish(GoalRepository goals,Draft wish,String worker,String question,UUID request,String body,List<Image> images) {
        goals.lock(wish);
        String id=wishTopics(wish.actor(),wish.id()).stream().findFirst().orElseThrow(NoSuchElementException::new);
        images=GoalImages.checked(images);
        String content=message(body,4000,images);
        lockOpen(wish.actor(),id);
        var fromRevision=wishQuestion(wish);
        if(fromRevision==null||!question.equals(fromRevision.questionId()))
            throw new IllegalStateException("The clarification changed. Reload the current wish.");
        var current=clarification(id);
        if(current!=null&&current.secretaryId()!=null&&!worker.equals(current.secretaryId()))
            throw new SecurityException("The current clarification is assigned to another secretary.");
        String post="secretary-wish-"+request;
        if(current!=null&&question.equals(current.questionId())&&post.equals(current.answerId())) {
            requireSameAnswer(id,post,content,images);
            return;
        }
        requirePending(id,question);
        if(!repo.jdbc().queryForList("SELECT id FROM discussion_post WHERE thread_id=? AND id=?",String.class,id,post).isEmpty())
            throw new IllegalStateException("This reply request was already used for another question.");
        recordAnswer(wish.actor(),id,question,post,"SECRETARY",content,images);
    }

    @Transactional public void managerClarification(GoalRepository goals,Draft wish,String advice,String knownAnswers) {
        goals.lock(wish);
        repo.jdbc().update("""
            INSERT INTO discussion_thread(id,actor,wish_id,title,updated_ms) VALUES(?,?,?,?,?)
             ON CONFLICT (actor,wish_id) DO NOTHING
            """,UUID.randomUUID().toString(),wish.actor(),wish.id(),wish.title(),System.currentTimeMillis());
        for(String id:wishTopics(wish.actor(),wish.id())) {
            if(!lockOpenIfAvailable(wish.actor(),id))continue;
            if(!answers(wish.actor(),wish.id()).equals(knownAnswers))
                throw new IllegalStateException("A clarification was answered during review. Submit the wish again.");
            String question="manager-"+wish.revision();
            var previous=clarification(id);
            if(previous!=null&&previous.answerId()==null
                    &&(previous.questionId().equals(question)||previous.questionId().startsWith(question+"-")))continue;
            if(previous!=null&&previous.answerId()!=null)
                question+="-"+AuthorityRepository.hash(previous.answerId()).substring(0,16);
            if(!add(wish.actor(),id,question,"MANAGER",advice,List.of()))continue;
            if(repo.jdbc().update("INSERT INTO discussion_clarification(thread_id,question_id) VALUES(?,?) ON CONFLICT DO NOTHING",id,question)==1)
                repo.jdbc().update("""
                    UPDATE discussion_clarification SET secretary_id=NULL,delegation_id=NULL
                     WHERE thread_id=? AND question_id<>? AND answer_id IS NULL
                    """,id,question);
        }
    }

    public String answers(String actor,String wish) {
        var replies=repo.jdbc().query("""
            SELECT q.body,a.body,a.image_count FROM discussion_thread t JOIN discussion_clarification c ON c.thread_id=t.id
              JOIN discussion_post q ON q.thread_id=c.thread_id AND q.id=c.question_id
              JOIN discussion_post a ON a.thread_id=c.thread_id AND a.id=c.answer_id
             WHERE t.actor=? AND t.wish_id=? ORDER BY a.created_ms DESC,a.id DESC LIMIT 3
            """,(rs,n)->"Question:\n"+rs.getString(1)+"\nAnswer:\n"+rs.getString(2)
                    +(rs.getInt(3)>0?"\nAttached images: "+rs.getInt(3):""),actor,wish);
        if(replies.isEmpty())return "";
        String context=replies.getFirst();
        for(String older:replies.subList(1,replies.size())) {
            if(context.length()+older.length()+2>8000)break;
            context=older+"\n\n"+context;
        }
        return context;
    }

    @Transactional public void employeeReply(String actor,String wish,String request,String body) {
        for(String id:wishTopics(actor,wish))add(actor,id,request,"EMPLOYEE",body,List.of());
    }

    private List<String> wishTopics(String actor,String wish) {
        return repo.jdbc().queryForList("SELECT id FROM discussion_thread WHERE actor=? AND wish_id=?",String.class,actor,wish);
    }

    private boolean add(String actor,String id,String post,String role,String body,List<Image> images) {
        long now=System.currentTimeMillis();
        String content=message(body,16000,images);
        if(repo.jdbc().update("""
            UPDATE discussion_thread SET updated_ms=? WHERE id=? AND actor=? AND closed=FALSE
            """,now,id,actor)==0)return false;
        repo.jdbc().update("""
            INSERT INTO discussion_post(thread_id,id,author_role,body,created_ms,images_json,image_count) VALUES(?,?,?,?,?,?,?)
             ON CONFLICT (thread_id,id) DO NOTHING
            """,id,post,role,content,now,repo.encode(images),images.size());
        return true;
    }

    private Topic find(String actor,String id) {
        return repo.jdbc().query("SELECT * FROM discussion_thread WHERE actor=? AND id=?",this::topic,actor,id)
                .stream().findFirst().orElseThrow(NoSuchElementException::new);
    }

    private Topic topic(java.sql.ResultSet rs,int number) throws java.sql.SQLException {
        return new Topic(rs.getString("id"),rs.getString("wish_id"),rs.getString("title"),
                rs.getBoolean("closed"),rs.getLong("updated_ms"));
    }

    private static String text(String value,int limit) {
        if(value==null||value.isBlank()||value.length()>limit||value.indexOf(0)>=0)
            throw new IllegalArgumentException("Enter valid discussion content.");
        return value.strip();
    }
    private static String message(String value,int limit,List<Image> images) {
        return !images.isEmpty()&&(value==null||value.isBlank())?"":text(value,limit);
    }
}
