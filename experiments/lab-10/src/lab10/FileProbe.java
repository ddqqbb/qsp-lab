package lab10;

import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.file.StandardOpenOption.*;

/** Actual JDK/Linux syscall probes using only caller-supplied fresh synthetic directories. */
public final class FileProbe {
    private static final FileAttribute<Set<PosixFilePermission>> DIR = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
    private static final FileAttribute<Set<PosixFilePermission>> FILE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
    private static int checks;
    @FunctionalInterface interface Action { void run() throws Exception; }
    static void check(boolean ok,String label) { if(!ok)throw new AssertionError(label);checks++;System.out.println("PASS "+label); }
    static void reject(String label,Action a) throws Exception {
        try { a.run(); throw new AssertionError("accepted "+label); }
        catch(IOException|IllegalArgumentException expected){ checks++;System.out.println("PASS reject "+label); }
    }
    static Path dir(Path parent,String name)throws IOException{return Files.createDirectory(parent.resolve(name),DIR);}
    static void write(Path p,byte[] bytes)throws IOException {
        try(var c=FileChannel.open(p,Set.of(CREATE_NEW,WRITE),FILE)){c.write(java.nio.ByteBuffer.wrap(bytes));c.force(true);}
    }
    static Process child(String mode,Path p,String...extra)throws IOException{
        var args=new ArrayList<String>();
        args.add(Path.of(System.getProperty("java.home"),"bin","java").toString());
        args.add("--enable-native-access=ALL-UNNAMED");args.add("-Djava.library.path="+System.getProperty("java.library.path"));
        args.add("-cp");args.add(System.getProperty("java.class.path"));args.add(FileProbe.class.getName());args.add(mode);args.add(p.toString());args.addAll(List.of(extra));
        return new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }
    static String line(Process p)throws Exception {
        FutureTask<String> read=new FutureTask<>(()->new BufferedReader(new InputStreamReader(p.getInputStream())).readLine());
        Thread t=new Thread(read,"bounded-child-output");t.setDaemon(true);t.start();return read.get(10,TimeUnit.SECONDS);
    }
    static void stop(Process p)throws Exception { if(p.isAlive()){p.destroyForcibly();check(p.waitFor(10,TimeUnit.SECONDS),"owned child terminated");} }
    static void send(Process p,String s)throws IOException{p.getOutputStream().write((s+"\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));p.getOutputStream().flush();}
    static void runChild(String[] args)throws Exception {
        Path p=Path.of(args[1]);
        if(args[0].equals("lock")){
            try(var c=FileChannel.open(p,Set.of(READ,WRITE,LinkOption.NOFOLLOW_LINKS))){
                var lock=c.tryLock();System.out.println(lock==null?"LOCK_BLOCKED":"LOCK_HELD");System.out.flush();
                if(lock==null)return;
                var in=new BufferedReader(new InputStreamReader(System.in));String cmd;
                while((cmd=in.readLine())!=null){
                    if(cmd.equals("ALIAS_CLOSE")){try(var alias=FileChannel.open(p,READ)){if(!alias.isOpen())throw new AssertionError();}System.out.println("ALIAS_CLOSED valid="+lock.isValid());System.out.flush();}
                    else if(cmd.equals("STOP"))break;
                }
                lock.release();
            }
        } else if(args[0].equals("race")){
            System.out.println("RACE_READY");System.out.flush();new BufferedReader(new InputStreamReader(System.in)).readLine();
            try(var safe=new SafeFiles(p)){
                try{safe.publish("race",new byte[]{(byte)Integer.parseInt(args[2])});System.out.println("RACE_PUBLISHED");}
                catch(FileAlreadyExistsException ex){System.out.println("RACE_EXISTING");}
                System.out.flush();
            }
        }
    }
    public static void main(String[] args)throws Exception {
        if(args.length>1){runChild(args);return;}
        Path run=Path.of(args[0]);Files.createDirectory(run,DIR);
        System.out.println("java="+System.getProperty("java.runtime.version")+" vendor="+System.getProperty("java.vendor"));
        System.out.println("os="+System.getProperty("os.name")+" arch="+System.getProperty("os.arch")+" version="+System.getProperty("os.version"));
        System.out.println("provider="+run.getFileSystem().provider().getClass().getName()+" fs="+Files.getFileStore(run).type());
        var jdk=dir(run,"jdk");write(jdk.resolve("a"),new byte[]{1});write(jdk.resolve("b"),new byte[]{2});
        check(Files.getPosixFilePermissions(jdk.resolve("a")).equals(FILE.value()),"JDK CREATE_NEW created0600");
        reject("JDK CREATE_NEW existing",()->write(jdk.resolve("a"),new byte[]{9}));
        Files.move(jdk.resolve("a"),jdk.resolve("b"),StandardCopyOption.ATOMIC_MOVE);
        check(Arrays.equals(Files.readAllBytes(jdk.resolve("b")),new byte[]{1}),"COUNTEREXAMPLE ATOMIC_MOVE overwrote existing target");
        try(var stream=Files.newDirectoryStream(jdk)){
            check(stream instanceof SecureDirectoryStream,"JDK SecureDirectoryStream available");
            @SuppressWarnings("unchecked") var secure=(SecureDirectoryStream<Path>)stream;
            write(jdk.resolve("c"),new byte[]{3});write(jdk.resolve("d"),new byte[]{4});
            secure.move(Path.of("c"),secure,Path.of("d"));
            check(Arrays.equals(Files.readAllBytes(jdk.resolve("d")),new byte[]{3}),"COUNTEREXAMPLE SecureDirectoryStream.move overwrote existing target");
        }
        try(var channel=FileChannel.open(jdk,READ)){channel.force(true);check(true,"JDK directory force returned (not power-loss proof)");}

        Path root=dir(run,"native");byte[] record=new byte[64];Arrays.fill(record,(byte)0x5a);
        try(var safe=new SafeFiles(root)){
            safe.proveAbsent("never-published");check(true,"absence proof sync without unlink");
            safe.publish("original",record);
            reject("absence proof refuses existing file",()->safe.proveAbsent("original"));
            check(Arrays.equals(safe.read("original"),record),"native no-replace publish fsync readback");
            check(Files.getPosixFilePermissions(root.resolve("original.enc")).equals(FILE.value()),"native creation0600");
            reject("native existing target",()->safe.publish("original",new byte[]{7}));
            check(Arrays.equals(safe.syncAndRead("original"),record),"target unchanged after EEXIST plus recovery sync");
            for(String ref:List.of("../x","/x","a/b","a\\b","%2e%2e","..","a.b",""))reject("noncanonical reference",()->safe.read(ref));
            Path outside=dir(run,"outside");write(outside.resolve("synthetic"),new byte[]{8});
            Files.createSymbolicLink(root.resolve("symlink.enc"),outside.resolve("synthetic"));
            reject("absence proof refuses symlink object",()->safe.proveAbsent("symlink"));
            reject("symlink read",()->safe.read("symlink"));reject("symlink delete",()->safe.delete("symlink"));
            check(Files.readAllBytes(outside.resolve("synthetic"))[0]==8,"symlink referent untouched");
            Files.createLink(root.resolve("alias.enc"),outside.resolve("synthetic"));
            reject("hardlink alias read",()->safe.read("alias"));reject("hardlink alias delete",()->safe.delete("alias"));
            safe.publish("perms",record);Files.setPosixFilePermissions(root.resolve("perms.enc"),PosixFilePermissions.fromString("rw-r--r--"));
            reject("changed file permissions",()->safe.read("perms"));
            Files.createDirectory(root.resolve("directory.enc"),DIR);reject("directory as file",()->safe.read("directory"));
            Process fifo=new ProcessBuilder("mkfifo","-m","600",root.resolve("fifo.enc").toString()).start();check(fifo.waitFor()==0,"synthetic FIFO created");
            reject("FIFO without blocking",()->safe.read("fifo"));
            write(root.resolve("large.enc"),new byte[65537]);reject("oversize before allocation",()->safe.read("large"));
            safe.publish("maximum",new byte[65536]);check(safe.read("maximum").length==65536,"bounded 65536 bytes accepted");
            safe.publish("delete",record);safe.delete("delete");safe.delete("delete");check(!Files.exists(root.resolve("delete.enc"),LinkOption.NOFOLLOW_LINKS),"delete and already-absent recovery sync exact parent");

            safe.publish("swap",record);CountDownLatch opened=new CountDownLatch(1),swapped=new CountDownLatch(1);
            var actor=Executors.newSingleThreadExecutor();var mutation=actor.submit(()->{
                try{if(!opened.await(5,TimeUnit.SECONDS))throw new AssertionError("read not opened");
                    Files.move(root.resolve("swap.enc"),root.resolve("retired.enc"));write(root.resolve("swap.enc"),new byte[]{9});
                }catch(Exception ex){throw new RuntimeException(ex);}finally{swapped.countDown();}
            });
            SafeFiles.readOpenProbeHook=()->{opened.countDown();try{if(!swapped.await(5,TimeUnit.SECONDS))throw new AssertionError("swap not observed");}catch(InterruptedException ex){throw new RuntimeException(ex);}};
            try{reject("actual file replacement after descriptor open",()->safe.read("swap"));mutation.get(5,TimeUnit.SECONDS);}
            finally{SafeFiles.readOpenProbeHook=null;actor.shutdownNow();}
            check(Files.exists(root.resolve("retired.enc"))&&Files.readAllBytes(root.resolve("swap.enc"))[0]==9,"swap injection hit; no caller record returned");
        }
        Path replace=dir(run,"replace");try(var safe=new SafeFiles(replace)){
            Files.move(replace,run.resolve("old-root"));Files.createDirectory(replace,DIR);
            reject("pinned directory replaced",()->safe.publish("blocked",record));
            check(!Files.exists(replace.resolve("blocked.enc"))&&!Files.exists(run.resolve("old-root/blocked.enc")),"replacement caused no publication to either directory");
        }
        Path permissive=dir(run,"permissive");Path child=dir(permissive,"child");Files.setPosixFilePermissions(permissive,PosixFilePermissions.fromString("rwxrwx---"));
        reject("group writable ancestor",()->{try(var ignored=new SafeFiles(child)){}});
        Files.setPosixFilePermissions(permissive,DIR.value());Files.createSymbolicLink(run.resolve("linked-root"),root);
        reject("symlink root component",()->{try(var ignored=new SafeFiles(run.resolve("linked-root"))){}});

        Path racing=dir(run,"racing");Process ra=child("race",racing,"17"),rb=child("race",racing,"29");
        try{
            check("RACE_READY".equals(line(ra))&&"RACE_READY".equals(line(rb)),"two independent JVM publishers ready");send(ra,"GO");send(rb,"GO");
            String ar=line(ra),br=line(rb);check(Set.of(ar,br).equals(Set.of("RACE_PUBLISHED","RACE_EXISTING")),"native concurrent no-replace exactly one winner");
            check(ra.waitFor(10,TimeUnit.SECONDS)&&rb.waitFor(10,TimeUnit.SECONDS)&&ra.exitValue()==0&&rb.exitValue()==0,"publisher children exited");
            try(var safe=new SafeFiles(racing)){byte[] got=safe.read("race");check(got.length==1&&(got[0]==17||got[0]==29),"one complete winner record retained");}
        }finally{stop(ra);stop(rb);}

        Path lockdir=dir(run,"lock");Path lockpath=lockdir.resolve("real-egress.lock");write(lockpath,new byte[0]);Object inode=Files.readAttributes(lockpath,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey();
        Process holder=child("lock",lockpath);
        try{
            check("LOCK_HELD".equals(line(holder)),"lifetime FileLock holder observed");Process contender=child("lock",lockpath);
            try{check("LOCK_BLOCKED".equals(line(contender)),"independent JVM blocked by held FileLock");check(contender.waitFor(10,TimeUnit.SECONDS),"blocked contender exited");}finally{stop(contender);}
            holder.destroyForcibly();check(holder.waitFor(10,TimeUnit.SECONDS),"actual holder SIGKILL and observed process exit");
            Process replacement=child("lock",lockpath);
            try{check("LOCK_HELD".equals(line(replacement)),"new JVM acquired only after original process exit");send(replacement,"STOP");check(replacement.waitFor(10,TimeUnit.SECONDS),"replacement exited");}finally{stop(replacement);}
            check(inode.equals(Files.readAttributes(lockpath,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey()),"lock inode never unlinked or replaced");
        }finally{stop(holder);}
        Path aliasdir=dir(run,"lock-alias-counterexample");Path aliaspath=aliasdir.resolve("real-egress.lock");write(aliaspath,new byte[0]);
        Process aliasHolder=child("lock",aliaspath);
        try{
            check("LOCK_HELD".equals(line(aliasHolder)),"alias fixture original JVM holds lock");
            send(aliasHolder,"ALIAS_CLOSE");check("ALIAS_CLOSED valid=true".equals(line(aliasHolder)),"alias descriptor closed while FileLock remains isValid");
            Process aliasContender=child("lock",aliaspath);
            try{
                check("LOCK_HELD".equals(line(aliasContender))&&aliasHolder.isAlive(),"COUNTEREXAMPLE alias close permits second JVM while first alive and isValid");
                send(aliasContender,"STOP");check(aliasContender.waitFor(10,TimeUnit.SECONDS),"alias contender exited");
            }finally{stop(aliasContender);}
            send(aliasHolder,"STOP");check(aliasHolder.waitFor(10,TimeUnit.SECONDS),"alias holder exited");
        }finally{stop(aliasHolder);}
        System.out.println("RESULT checks="+checks+" status=PASS limits=process-not-powerloss;caller-mutex-and-business-fence-required;no-malicious-sameuid-guarantee");
    }
}
