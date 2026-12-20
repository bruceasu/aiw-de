package me.asu.aidev.worker.application;

import me.asu.aidev.worker.domain.Worker;
import me.asu.aidev.worker.domain.WorkerId;
import me.asu.aidev.worker.domain.WorkerStatus;
import me.asu.aidev.worker.port.WorkerRepository;
import java.time.Clock;
import java.util.NoSuchElementException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkerService {
    @Autowired private org.springframework.beans.factory.ObjectProvider<me.asu.aidev.modelauth.ModelConnections> modelConnections;
    @Autowired private WorkerRegistrationService registrations;
    @Autowired private me.asu.aidev.execution.config.FactoryWorkerRegistry factoryRegistrations;
    private me.asu.aidev.execution.config.ExecutionConfigurations configurations;
    @Autowired public void setExecutionConfigurations(me.asu.aidev.execution.config.ExecutionConfigurations configurations) { this.configurations=configurations; }
    private me.asu.aidev.authority.AuthorityBoundary delegation;
    @Autowired
    public void setAuthorityBoundary(me.asu.aidev.authority.AuthorityBoundary delegation) { this.delegation = delegation; }
    private final WorkerRepository workers;
    private final Clock clock;

    @Autowired
    public WorkerService(WorkerRepository workers) {
        this(workers, Clock.systemUTC());
    }

    WorkerService(WorkerRepository workers, Clock clock) {
        this.workers = workers;
        this.clock = clock;
    }

    @Transactional
    public Worker register(RegisterWorkerCommand command) {
        if(delegation!=null)delegation.requireWorker(command.workerId().value(),false);
        if(modelConnections!=null)modelConnections.getObject().validateRegistration(command);
        if (delegation != null) {
            delegation.registered(command.workerId().value());
        }
        var now = clock.instant();
        Worker worker = new Worker(command.workerId(), command.runtimeType(), command.capabilities(),
                command.maxConcurrency(), 0, WorkerStatus.ACTIVE, now, now, now);
        workers.register(worker);
        if(registrations!=null) registrations.registered(worker.id().value());
        if(factoryRegistrations!=null) factoryRegistrations.registered(worker.id().value());
        if(configurations!=null) configurations.invalidateWorker(worker.id().value());
        return workers.find(command.workerId()).orElseThrow();
    }

    @Transactional
    public void heartbeat(WorkerId workerId) {
        if(delegation!=null)delegation.requireWorker(workerId.value(),false);
        if (!workers.heartbeat(workerId, clock.instant())) {
            throw new NoSuchElementException("worker not found: " + workerId.value());
        }
        if(factoryRegistrations!=null) factoryRegistrations.heartbeat(workerId.value());
    }

    @Transactional
    public void drain(WorkerId workerId) {
        if(delegation!=null)delegation.requireWorker(workerId.value(),false);
        if (delegation != null) delegation.changing("WORKER:" + workerId.value());
        if (!workers.changeStatus(workerId, WorkerStatus.DRAINING, clock.instant())) {
            throw new IllegalStateException("worker not found: " + workerId.value());
        }
    }

    @Transactional
    public void offline(WorkerId workerId) {
        if(delegation!=null)delegation.requireWorker(workerId.value(),false);
        if (delegation != null) delegation.changing("WORKER:" + workerId.value());
        if (!workers.changeStatus(workerId, WorkerStatus.OFFLINE, clock.instant())) {
            throw new IllegalStateException("worker not found: " + workerId.value());
        }
    }

    @Transactional(readOnly = true)
    public Worker get(WorkerId workerId) {
        return workers.find(workerId).orElseThrow(() -> new IllegalStateException("worker not found: " + workerId.value()));
    }
}
