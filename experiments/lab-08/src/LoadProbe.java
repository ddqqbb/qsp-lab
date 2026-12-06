import java.lang.management.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;

/** Actual wall-time load; synthetic connection phases and explicit in-memory closure acknowledgements. */
public final class LoadProbe {
    static final long SEED=0x8B0A2026L, INTERVAL=120_000, DURATION=5_000_000, FACT_PERIOD=25_000;
    static final int SCOPES=24, FACTS=(int)(DURATION/FACT_PERIOD), DISPLAYS=12;
    static final ThreadMXBean THREADS=ManagementFactory.getThreadMXBean();
    static final com.sun.management.OperatingSystemMXBean OS=(com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
    static volatile long sink;
    static long iterationsPerUnit;
    record Event(String trial,String kind,String key,String phase,long scheduledUs,long evaluationUs,long finishUs,String outcome,long cpuNs,long checksum) {}
    static final List<Event> ALL=new ArrayList<>();
    static final List<String> SUMMARY=new ArrayList<>(), FAIRNESS=new ArrayList<>();
    static void require(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    static long burn(long iterations,long seed) {
        long x=seed|1;
        for(long i=0;i<iterations;i++){x^=x<<13;x^=x>>>7;x^=x<<17;x+=i*0x9e3779b97f4a7c15L;}
        sink=x;return x;
    }
    static long cpu(){return THREADS.getCurrentThreadCpuTime();}
    static void calibrate() {
        require(THREADS.isCurrentThreadCpuTimeSupported(),"actual thread CPU clock required");
        THREADS.setThreadCpuTimeEnabled(true);
        for(int i=0;i<20;i++)burn(300_000,SEED+i);
        long[] samples=new long[7];
        for(int i=0;i<samples.length;i++){long start=cpu();burn(1_000_000,SEED+i);samples[i]=cpu()-start;}
        Arrays.sort(samples);iterationsPerUnit=Math.max(1000,Math.min(20_000_000,1_000_000L*1_000_000L/samples[3]));
        System.out.printf("CALIBRATION\tseed=%d\titerationsPerApproxCpuMs=%d\tmedian1mIterationsCpuNs=%d%n",SEED,iterationsPerUnit,samples[3]);
    }
    static String phase(long us) {return us<1_000_000?"normal":us<2_000_000?"burst":us<3_500_000?"overload":us<DURATION?"recovery":"drain";}
    static int cost(int scope,long scheduled) {
        return switch(phase(scheduled)) {case "normal","recovery" -> 2;case "burst" -> (mix(scope)%6==0?30:3);default ->25;};
    }
    static long mix(int i){long x=SEED+i*0x9e3779b97f4a7c15L;x^=x>>>33;return x&Long.MAX_VALUE;}
    static long quantile(List<Long> values,double q) {
        if(values.isEmpty())return -1;List<Long> sorted=new ArrayList<>(values);Collections.sort(sorted);
        return sorted.get(Math.max(0,(int)Math.ceil(q*sorted.size())-1));
    }
    static final class Scope {
        final int id;final String name;final RoundGate gate;final AtomicBoolean wake=new AtomicBoolean();
        final AtomicInteger executing=new AtomicInteger();
        Scope(int id,boolean stagger){this.id=id;name=(id%2==0?"REAL":"SHADOW")+"-"+id;
            gate=new RoundGate(name,"fixed-plan-1",stagger?id*INTERVAL/SCOPES:0,INTERVAL);}
    }
    static void trial(SharedPool.Policy policy,boolean stagger,int sample) throws Exception {
        String name=policy+"_"+(stagger?"natural":"aligned")+"_"+sample;
        List<Event> events=Collections.synchronizedList(new ArrayList<>());
        Scope[] scopes=new Scope[SCOPES];for(int i=0;i<SCOPES;i++)scopes[i]=new Scope(i,stagger);
        var history=new BacktestCursor(new BacktestCursor.SharedSlot(),"BT-"+name,59,15);
        String historyOwner="single-history-owner";require(history.claim(historyOwner),"single history claim");
        AtomicReference<BacktestCursor.Step> pendingHistory=new AtomicReference<>();
        AtomicBoolean historyQueued=new AtomicBoolean();
        AtomicInteger factDone=new AtomicInteger(),displayDone=new AtomicInteger(),roundParallel=new AtomicInteger(),peakParallel=new AtomicInteger();
        AtomicLong historyCompletedAt=new AtomicLong(-1),historyChecksum=new AtomicLong(),displayChecksum=new AtomicLong();
        long origin=System.nanoTime(),processCpuStart=OS.getProcessCpuTime();
        int nextFact=0,nextDisplay=0,rotation=0,maxFactBacklog=0,maxPendingWakes=0;long peakHeap=0,maxTickGap=0,lastTick=origin;
        SharedPool.Snapshot finalPool;
        try(var pool=new SharedPool(policy,4,2,32,8L*1024*1024)) {
            while(true) {
                long tick=System.nanoTime(),now=(tick-origin)/1000;
                maxTickGap=Math.max(maxTickGap,tick-lastTick);lastTick=tick;
                peakHeap=Math.max(peakHeap,ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                int dueFacts=(int)Math.min(FACTS,now/FACT_PERIOD+1);maxFactBacklog=Math.max(maxFactBacklog,dueFacts-factDone.get());
                // Fixed open-loop arrivals: rejected offers retain the same fact identity and original release time.
                while(nextFact<dueFacts) {
                    final int f=nextFact;final long scheduled=f*FACT_PERIOD;
                    AtomicLong started=new AtomicLong();
                    boolean offered=pool.offer("fact/"+f,SharedPool.Kind.ESSENTIAL,f%4==0?1:0,32*1024,
                        ()->started.set((System.nanoTime()-origin)/1000),()->{
                            long cpu0=cpu(),checksum=burn(iterationsPerUnit,SEED+f),end=(System.nanoTime()-origin)/1000;
                            events.add(new Event(name,"FACT","fact/"+f,phase(scheduled),scheduled,started.get(),end,"PROCESSED",cpu()-cpu0,checksum));factDone.incrementAndGet();
                        });
                    if(!offered)break;nextFact++;
                }
                if(now<DURATION) {
                    for(int k=0;k<SCOPES;k++) {
                        Scope scope=scopes[(rotation+k)%SCOPES];var view=scope.gate.view();
                        if(now<scope.gate.anchorUs()||Math.floorDiv(now-scope.gate.anchorUs(),INTERVAL)<view.nextIndex()||!scope.wake.compareAndSet(false,true))continue;
                        AtomicReference<RoundGate.Context> context=new AtomicReference<>();
                        boolean offered=pool.offer("wake/"+scope.name,SharedPool.Kind.LIVE,scope.id%3==0?2:0,64*1024,
                            ()->{long at=(System.nanoTime()-origin)/1000;
                                if(at<DURATION)context.set(scope.gate.activate(at));
                                if(context.get()!=null){require(scope.executing.incrementAndGet()==1,"same scope overlap");int p=roundParallel.incrementAndGet();peakParallel.accumulateAndGet(p,Math::max);}},
                            ()->{try {
                                var ctx=context.get();if(ctx==null)return;
                                long cpu0=cpu(),checksum=burn(iterationsPerUnit*cost(scope.id,ctx.key().scheduledAt()),SEED+scope.id+ctx.key().index());
                                long end=(System.nanoTime()-origin)/1000;var result=scope.gate.finish(ctx,end,true,true);
                                require(result==RoundGate.Outcome.COMMITTED||result==RoundGate.Outcome.EXPIRED,"unexpected completion "+result);
                                if(result==RoundGate.Outcome.COMMITTED)require(end<ctx.deadlineUs(),"late model commit");
                                events.add(new Event(name,"LIVE",scope.name+"/"+ctx.key().index(),phase(ctx.key().scheduledAt()),ctx.key().scheduledAt(),ctx.evaluationAtUs(),end,result.name(),cpu()-cpu0,checksum));
                                scope.executing.decrementAndGet();roundParallel.decrementAndGet();
                            }finally{scope.wake.set(false);}});
                        if(!offered)scope.wake.set(false);
                    }
                    rotation=(rotation+1)%SCOPES;
                }
                maxPendingWakes=Math.max(maxPendingWakes,(int)Arrays.stream(scopes).filter(s->s.wake.get()).count());
                // Both policies receive the same finite display burst and complete historical input.
                if(now>=1_000_000) {
                    if(nextDisplay<DISPLAYS) {
                        final int d=nextDisplay;AtomicLong started=new AtomicLong();
                        if(pool.offer("display/"+d,SharedPool.Kind.DISPLAY,6,512*1024,
                            ()->started.set((System.nanoTime()-origin)/1000),()->{
                                long cpu0=cpu(),checksum=burn(iterationsPerUnit*80,SEED+d),end=(System.nanoTime()-origin)/1000;
                                events.add(new Event(name,"DISPLAY","display/"+d,"burst",1_000_000,started.get(),end,"DONE",cpu()-cpu0,checksum));
                                displayChecksum.getAndAccumulate(checksum,(a,b)->a^b);displayDone.incrementAndGet();}))nextDisplay++;
                    }
                    if(!history.complete()&&!historyQueued.get()) {
                        if(pendingHistory.get()==null)pendingHistory.set(history.next(historyOwner));
                        final var step=pendingHistory.get();require(step!=null,"history cursor lost pending stage");
                        historyQueued.set(true);AtomicLong started=new AtomicLong();
                        if(!pool.offer("history/"+step.second()+"/"+step.stage(),SharedPool.Kind.HISTORY,step.stage()==BacktestCursor.Stage.CHECKPOINT?1:0,128*1024,
                            ()->started.set((System.nanoTime()-origin)/1000),()->{
                                long cpu0=cpu(),checksum=burn(iterationsPerUnit*(step.stage()==BacktestCursor.Stage.ROUND?6:3),SEED+step.second()*7L+step.stage().ordinal()),end=(System.nanoTime()-origin)/1000;
                                history.ack(historyOwner,step); // explicit synthetic checkpoint/closure; never infer it from Future completion
                                events.add(new Event(name,"BT",step.second()+"/"+step.stage(),phase(end),step.second()*1_000_000L,started.get(),end,"ACK_MODEL",cpu()-cpu0,checksum));
                                historyChecksum.getAndAccumulate(checksum,(a,b)->a^b);pendingHistory.set(null);historyQueued.set(false);
                                if(history.complete())historyCompletedAt.set(end);
                            }))historyQueued.set(false);
                    }
                }
                if(pool.failure().isPresent())throw new AssertionError("worker failure",pool.failure().get());
                if(now>=DURATION&&factDone.get()==FACTS&&displayDone.get()==DISPLAYS&&history.complete()
                    &&Arrays.stream(scopes).noneMatch(s->s.wake.get())&&pool.snapshot().active()==0&&pool.snapshot().queued()==0)break;
                require(now<15_000_000,"finite drain deadline exceeded; pending retained, never ready");
                LockSupport.parkNanos(500_000);
            }
            require(pool.awaitIdle(1000),"pool drain");finalPool=pool.snapshot();
            require(finalPool.failed()==0&&finalPool.peakActive()<=4&&finalPool.peakConnections()<=2&&finalPool.peakQueue()<=32&&finalPool.peakBytes()<=8L*1024*1024,"shared resource bounds");
            if(policy==SharedPool.Policy.RESERVED)require(finalPool.peakBackgroundActive()<=1,"background admission bound");
        }
        require(history.snapshot().checkpointSecond()==59&&history.snapshot().committedRounds()==4,"all history seconds and planned points");
        history.releaseCompleted(historyOwner);
        require(factDone.get()==FACTS&&displayDone.get()==DISPLAYS,"no accepted fact/display lost");
        long elapsed=(System.nanoTime()-origin)/1000,processCpu=OS.getProcessCpuTime()-processCpuStart;
        List<Event> frozen=List.copyOf(events);Set<String> unique=new HashSet<>();
        for(Event e:frozen)require(unique.add(e.kind+":"+e.key),"duplicate work identity "+e);
        long acceptedRounds=frozen.stream().filter(e->e.kind.equals("LIVE")).count();
        long committed=frozen.stream().filter(e->e.kind.equals("LIVE")&&e.outcome.equals("COMMITTED")).count();
        long opportunities=0,minScope=Long.MAX_VALUE,maxScope=0;
        for(Scope s:scopes) {
            long opp=1+(DURATION-1-s.gate.anchorUs())/INTERVAL;opportunities+=opp;
            List<Event> own=frozen.stream().filter(e->e.kind.equals("LIVE")&&e.key.startsWith(s.name+"/")).toList();
            long done=own.stream().filter(e->e.outcome.equals("COMMITTED")).count();minScope=Math.min(minScope,done);maxScope=Math.max(maxScope,done);
            require(own.size()<=opp&&s.gate.view().active()==null&&s.executing.get()==0,"scope accounted and closed");
            long maxStartLag=own.stream().mapToLong(e->e.evaluationUs-e.scheduledUs).max().orElse(-1);
            FAIRNESS.add(String.join(",",name,s.name,Long.toString(s.gate.anchorUs()),Long.toString(opp),Integer.toString(own.size()),Long.toString(done),Long.toString(own.size()-done),Long.toString(opp-own.size()),Long.toString(maxStartLag)));
        }
        for(String phase:List.of("normal","burst","overload","recovery")) {
            List<Event> facts=frozen.stream().filter(e->e.kind.equals("FACT")&&e.phase.equals(phase)).toList();
            List<Event> rounds=frozen.stream().filter(e->e.kind.equals("LIVE")&&e.phase.equals(phase)).toList();
            List<Long> lat=facts.stream().map(e->e.finishUs-e.scheduledUs).toList();
            List<Long> live=rounds.stream().filter(e->e.outcome.equals("COMMITTED")).map(e->e.finishUs-e.scheduledUs).toList();
            long phaseOpp=0;
            for(Scope s:scopes)for(long t=s.gate.anchorUs();t<DURATION;t+=INTERVAL)if(phase(t).equals(phase))phaseOpp++;
            long ok=rounds.stream().filter(e->e.outcome.equals("COMMITTED")).count();
            SUMMARY.add(String.join(",",name,phase,Long.toString(phaseOpp),Integer.toString(rounds.size()),Long.toString(ok),Long.toString(rounds.size()-ok),Long.toString(phaseOpp-rounds.size()),Integer.toString(facts.size()),Long.toString(quantile(lat,.5)),Long.toString(quantile(lat,.95)),Long.toString(quantile(lat,.99)),Long.toString(quantile(lat,1)),Long.toString(quantile(live,.95))));
        }
        ALL.addAll(frozen);
        System.out.printf(Locale.ROOT,"LOAD\t%s\topportunities=%d\tstarted=%d\tmodelCommitted=%d\texpired=%d\tnotStarted=%d\tfacts=%d\tminScope=%d\tmaxScope=%d\tpeakParallel=%d\tpeakWakes=%d\tmaxFactBacklog=%d\tmaxTickGapUs=%d\theapPeakBytes=%d\tprocessCpuMs=%.3f\telapsedMs=%.3f\thistoryDoneMs=%.3f\thistoryChecksum=%d\tdisplayChecksum=%d\tpool=%s%n",
            name,opportunities,acceptedRounds,committed,acceptedRounds-committed,opportunities-acceptedRounds,FACTS,minScope,maxScope,peakParallel.get(),maxPendingWakes,maxFactBacklog,maxTickGap/1000,peakHeap,processCpu/1e6,elapsed/1000.,historyCompletedAt.get()/1000.,historyChecksum.get(),displayChecksum.get(),finalPool);
    }
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]);Files.createDirectories(out);calibrate();
        SUMMARY.add("trial,phase,opportunities,started,model_committed,expired,not_started,facts,fact_p50_us,fact_p95_us,fact_p99_us,fact_max_us,committed_live_p95_us");
        FAIRNESS.add("trial,scope,anchor_us,opportunities,started,model_committed,expired,not_started,max_start_lag_us");
        int repetitions=args.length>1?Integer.parseInt(args[1]):3;
        for(int sample=1;sample<=repetitions;sample++)for(boolean stagger:new boolean[]{false,true}) {
            SharedPool.Policy[] order=sample%2==1?new SharedPool.Policy[]{SharedPool.Policy.FIFO,SharedPool.Policy.RESERVED}:new SharedPool.Policy[]{SharedPool.Policy.RESERVED,SharedPool.Policy.FIFO};
            for(var p:order)trial(p,stagger,sample);
        }
        Files.write(out.resolve("summary.csv"),SUMMARY);Files.write(out.resolve("scopes.csv"),FAIRNESS);
        List<String> raw=new ArrayList<>();raw.add("trial,kind,key,phase,scheduled_us,evaluation_us,finish_us,outcome,cpu_ns,checksum");
        ALL.sort(Comparator.comparing(Event::trial).thenComparingLong(Event::finishUs).thenComparing(Event::key));
        for(Event e:ALL)raw.add(String.join(",",e.trial,e.kind,e.key,e.phase,Long.toString(e.scheduledUs),Long.toString(e.evaluationUs),Long.toString(e.finishUs),e.outcome,Long.toString(e.cpuNs),Long.toString(e.checksum)));
        Files.write(out.resolve("events.csv"),raw);
        System.out.println("LOAD_PASS\ttrials="+(repetitions*4)+"\tseed="+SEED+"\titerationsPerUnit="+iterationsPerUnit);
    }
}
