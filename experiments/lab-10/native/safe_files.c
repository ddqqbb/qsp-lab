#define _GNU_SOURCE
#include <jni.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <fcntl.h>
#include <unistd.h>
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <limits.h>

/* Deliberately Linux-only, no fallback from unavailable renameat2/fsync.
 * Native functions require the caller's one storage mutex. Not thread safe by themselves.
 * All buffers contain bounded ciphertext except the explicitly supported 32-byte master.
 */
#define MAX_NODES 64
#define LIMIT 65536
struct node { int fd; char name[NAME_MAX+1]; struct stat original; };
struct root { int n; unsigned long attempt; struct node chain[MAX_NODES]; };

static void fail(JNIEnv *e, const char *message) {
    if (!(*e)->ExceptionCheck(e)) {
        jclass c = (*e)->FindClass(e, "java/io/IOException");
        (*e)->ThrowNew(e,c,message);
    }
}
static void sysfail(JNIEnv *e, const char *op) {
    char msg[160]; int code=errno;
    snprintf(msg,sizeof msg,"%s: errno=%d",op,code); fail(e,msg);
}
static int identity(const struct stat *a,const struct stat *b) {
    return a->st_dev==b->st_dev && a->st_ino==b->st_ino && a->st_uid==b->st_uid
        && a->st_gid==b->st_gid && a->st_mode==b->st_mode;
}
static int stable(const struct stat *a,const struct stat *b) {
    return identity(a,b) && a->st_nlink==b->st_nlink && a->st_size==b->st_size
        && a->st_mtim.tv_sec==b->st_mtim.tv_sec && a->st_mtim.tv_nsec==b->st_mtim.tv_nsec
        && a->st_ctim.tv_sec==b->st_ctim.tv_sec && a->st_ctim.tv_nsec==b->st_ctim.tv_nsec;
}
static void free_root(struct root *r) {
    if(r){for(int i=r->n-1;i>=0;--i)close(r->chain[i].fd);free(r);}
}
static int verify_root(JNIEnv *e, struct root *r) {
    for(int i=0;i<r->n;i++) {
        struct stat a,b;
        if(fstat(r->chain[i].fd,&a)<0){sysfail(e,"fstat directory");return -1;}
        if(!identity(&a,&r->chain[i].original) || !S_ISDIR(a.st_mode) || (a.st_mode&0022)) {
            fail(e,"directory descriptor identity or permissions changed");return -1;
        }
        if(i && (fstatat(r->chain[i-1].fd,r->chain[i].name,&b,AT_SYMLINK_NOFOLLOW)<0
                || !identity(&a,&b))) {fail(e,"directory name no longer identifies pinned descriptor");return -1;}
    }
    return 0;
}
static int regular(JNIEnv *e,int fd,struct stat *a) {
    if(fstat(fd,a)<0){sysfail(e,"fstat file");return -1;}
    if(!S_ISREG(a->st_mode) || (a->st_mode&07777)!=0600 || a->st_uid!=geteuid()
            || a->st_nlink!=1 || a->st_size<0 || a->st_size>LIMIT) {
        fail(e,"unsafe file type, owner, permission, alias count or size");return -1;
    }
    return 0;
}
static int exact_name(JNIEnv *e,int d,const char *name,const struct stat *a) {
    struct stat b;
    if(fstatat(d,name,&b,AT_SYMLINK_NOFOLLOW)<0){sysfail(e,"fstatat exact name");return -1;}
    if(!identity(a,&b) || a->st_nlink!=b.st_nlink || a->st_size!=b.st_size) {
        fail(e,"file name no longer identifies opened object");return -1;
    }
    return 0;
}
static int safe_name(const char *s) {
    if(!strcmp(s,"master.key"))return 1;
    size_t n=strlen(s);if(n<5||n>132||strcmp(s+n-4,".enc"))return 0;
    for(size_t i=0;i<n-4;i++)if(!((s[i]>='a'&&s[i]<='z')||(s[i]>='A'&&s[i]<='Z')
       ||(s[i]>='0'&&s[i]<='9')||s[i]=='_'||s[i]=='-'))return 0;
    return 1;
}
static int read_bytes(JNIEnv *e,struct root *r,const char *name,unsigned char **result,int *length,int sync) {
    int fd=-1,rc=-1,d=r->chain[r->n-1].fd; unsigned char *buf=NULL; struct stat a,b;
    if(verify_root(e,r)<0)goto out;
    fd=openat(d,name,O_RDONLY|O_NOFOLLOW|O_NONBLOCK|O_CLOEXEC);
    if(fd<0){sysfail(e,"openat read");goto out;}
    if(regular(e,fd,&a)<0 || exact_name(e,d,name,&a)<0)goto out;
    jclass cls=(*e)->FindClass(e,"lab10/SafeFiles");
    jmethodID hook=(*e)->GetStaticMethodID(e,cls,"afterReadOpenForProbe","()V");
    if(!hook)goto out;
    (*e)->CallStaticVoidMethod(e,cls,hook);if((*e)->ExceptionCheck(e))goto out;
    if(sync && (fsync(fd)<0 || fsync(d)<0)){sysfail(e,"recovery fsync");goto out;}
    buf=malloc((size_t)a.st_size+1);if(!buf){fail(e,"bounded allocation failed");goto out;}
    size_t done=0;
    while(done<(size_t)a.st_size){ssize_t n=read(fd,buf+done,(size_t)a.st_size-done);
        if(n<0&&errno==EINTR)continue;
        if(n<=0){fail(e,"short or failed read");goto out;}done+=(size_t)n;}
    unsigned char extra; ssize_t more;
    do{more=read(fd,&extra,1);}while(more<0&&errno==EINTR);
    if(more!=0){fail(e,"trailing bytes or failed end check");goto out;}
    if(regular(e,fd,&b)<0 || !stable(&a,&b) || exact_name(e,d,name,&b)<0 || verify_root(e,r)<0) {
        fail(e,"file changed during read");goto out;
    }
    *length=(int)done;*result=buf;buf=NULL;rc=0;
out:
    if(fd>=0 && close(fd)<0) { sysfail(e,"close read handle"); rc=-1; }
    if(buf){explicit_bzero(buf,(size_t)(a.st_size>=0&&a.st_size<=LIMIT?a.st_size:0));free(buf);}
    return rc;
}
static int phase(JNIEnv *e,int configured,int current) {
    jclass cls=(*e)->FindClass(e,"lab10/SafeFiles");
    jmethodID hook=(*e)->GetStaticMethodID(e,cls,"afterPublishPhaseForProbe","(I)V");
    if(!hook)return -1;
    (*e)->CallStaticVoidMethod(e,cls,hook,(jint)current);if((*e)->ExceptionCheck(e))return -1;
    if(configured==current){printf("FILE_PHASE_HIT phase=%d\n",current);fflush(stdout);_exit(80+current);}
    return 0;
}

JNIEXPORT jlong JNICALL Java_lab10_SafeFiles_openRoot(JNIEnv *e,jclass cls,jstring path) {
    (void)cls;const char *p=(*e)->GetStringUTFChars(e,path,NULL);if(!p)return 0;
    struct root *r=calloc(1,sizeof *r);char copy[PATH_MAX];
    if(!r){fail(e,"root allocation failed");goto bad;}
    if(p[0]!='/' || strlen(p)>=sizeof copy || strstr(p,"//")){fail(e,"non-canonical absolute root");goto bad;}
    for(const unsigned char *q=(const unsigned char*)p;*q;q++)if(*q>=128){fail(e,"probe requires ASCII root path");goto bad;}
    strcpy(copy,p);r->chain[0].fd=open("/",O_RDONLY|O_DIRECTORY|O_NOFOLLOW|O_CLOEXEC);
    if(r->chain[0].fd<0){sysfail(e,"open root anchor");goto bad;}r->n=1;
    if(fstat(r->chain[0].fd,&r->chain[0].original)<0){sysfail(e,"root anchor fstat");goto bad;}
    char *save=NULL,*part=strtok_r(copy+1,"/",&save);
    while(part){if(!strcmp(part,".")||!strcmp(part,"..")||strlen(part)>NAME_MAX||r->n>=MAX_NODES){fail(e,"unsafe root component");goto bad;}
        struct node *n=&r->chain[r->n];strcpy(n->name,part);
        n->fd=openat(r->chain[r->n-1].fd,part,O_RDONLY|O_DIRECTORY|O_NOFOLLOW|O_CLOEXEC);
        if(n->fd<0){sysfail(e,"openat directory");goto bad;}r->n++;
        if(fstat(n->fd,&n->original)<0){sysfail(e,"fstat directory");goto bad;}part=strtok_r(NULL,"/",&save);
    }
    struct stat *last=&r->chain[r->n-1].original;
    if(last->st_uid!=geteuid() || (last->st_mode&07777)!=0700 || verify_root(e,r)<0){fail(e,"root must be owned 0700 with trusted nonshared ancestors");goto bad;}
    (*e)->ReleaseStringUTFChars(e,path,p);return (jlong)(intptr_t)r;
bad: if(p)(*e)->ReleaseStringUTFChars(e,path,p);free_root(r);return 0;
}
JNIEXPORT void JNICALL Java_lab10_SafeFiles_publish0(JNIEnv *e,jclass cls,jlong handle,jstring name,jbyteArray input,jint stop) {
    (void)cls;struct root *r=(struct root*)(intptr_t)handle;const char *n=(*e)->GetStringUTFChars(e,name,NULL);
    if(!n)return;
    int fd=-1,d=r->chain[r->n-1].fd;unsigned char *data=NULL,*readback=NULL;struct stat st;int size=0,got=0;
    if(!input || !safe_name(n) || stop<0 || stop>5){fail(e,"invalid publish parameters");goto out;}
    size=(*e)->GetArrayLength(e,input);if(size<1||size>LIMIT){fail(e,"record size outside bound");goto out;}
    data=malloc((size_t)size);if(!data){fail(e,"bounded allocation failed");goto out;}
    (*e)->GetByteArrayRegion(e,input,0,size,(jbyte*)data);if((*e)->ExceptionCheck(e))goto out;
    if(verify_root(e,r)<0)goto out;
    char temp[200];snprintf(temp,sizeof temp,".pending-%s-%ld-%lu",n,(long)getpid(),++r->attempt);
    fd=openat(d,temp,O_RDWR|O_CREAT|O_EXCL|O_NOFOLLOW|O_CLOEXEC,0600);
    if(fd<0){sysfail(e,"openat CREATE_NEW");goto out;}
    if(regular(e,fd,&st)<0)goto out;
    size_t done=0;while(done<(size_t)size){ssize_t count=write(fd,data+done,(size_t)size-done);
        if(count<0&&errno==EINTR)continue;
        if(count<=0){sysfail(e,"write record");goto out;}
        done+=(size_t)count;}
    if(phase(e,stop,1)<0)goto out;
    if(fsync(fd)<0){sysfail(e,"fsync file");goto out;}if(phase(e,stop,2)<0)goto out;
    if(regular(e,fd,&st)<0||exact_name(e,d,temp,&st)<0||verify_root(e,r)<0)goto out;
    /* Caller authenticates the bounded input before invocation. Re-reading the exact
       temporary descriptor and comparing every byte ties that authenticated record
       to the actual temp before publication; not merely the intended write buffer. */
    readback=malloc((size_t)size);if(!readback){fail(e,"bounded allocation failed");goto out;}
    got=size;size_t checked=0;
    while(checked<(size_t)size){ssize_t count=pread(fd,readback+checked,(size_t)size-checked,(off_t)checked);
        if(count<0&&errno==EINTR)continue;
        if(count<=0){fail(e,"temporary readback failed");goto out;}checked+=(size_t)count;}
    struct stat after;
    if(memcmp(data,readback,(size_t)size)||regular(e,fd,&after)<0||!stable(&st,&after)
            ||exact_name(e,d,temp,&after)<0||verify_root(e,r)<0){fail(e,"temporary readback changed");goto out;}
    explicit_bzero(readback,(size_t)got);free(readback);readback=NULL;got=0;
    if(syscall(SYS_renameat2,d,temp,d,n,RENAME_NOREPLACE)<0){
        if(errno==EEXIST){jclass c=(*e)->FindClass(e,"java/nio/file/FileAlreadyExistsException");(*e)->ThrowNew(e,c,"target already exists; retained original and attempt");}
        else sysfail(e,"renameat2 NOREPLACE");
        goto out;}
    if(phase(e,stop,3)<0)goto out;
    if(fsync(d)<0){sysfail(e,"fsync parent directory");goto out;}if(phase(e,stop,4)<0)goto out;
    if(exact_name(e,d,n,&st)<0)goto out;
    if(read_bytes(e,r,n,&readback,&got,0)<0)goto out;
    if(got!=size||memcmp(data,readback,(size_t)size)){fail(e,"published readback differs");goto out;}
    if(phase(e,stop,5)<0)goto out;
out:
    if(fd>=0 && close(fd)<0)sysfail(e,"close published handle");
    if(data){explicit_bzero(data,(size_t)size);free(data);}
    if(readback){explicit_bzero(readback,(size_t)got);free(readback);}
    (*e)->ReleaseStringUTFChars(e,name,n);
}
JNIEXPORT jbyteArray JNICALL Java_lab10_SafeFiles_read0(JNIEnv *e,jclass cls,jlong handle,jstring name,jboolean sync) {
    (void)cls;struct root *r=(struct root*)(intptr_t)handle;const char *n=(*e)->GetStringUTFChars(e,name,NULL);if(!n)return NULL;
    unsigned char *data=NULL;int size=0;jbyteArray result=NULL;
    if(!safe_name(n)){fail(e,"invalid read name");goto out;}
    if(read_bytes(e,r,n,&data,&size,sync)<0)goto out;
    result=(*e)->NewByteArray(e,size);if(result)(*e)->SetByteArrayRegion(e,result,0,size,(jbyte*)data);
out:if(data){explicit_bzero(data,(size_t)size);free(data);}(*e)->ReleaseStringUTFChars(e,name,n);return result;
}
JNIEXPORT void JNICALL Java_lab10_SafeFiles_delete0(JNIEnv *e,jclass cls,jlong handle,jstring name) {
    (void)cls;struct root *r=(struct root*)(intptr_t)handle;const char *n=(*e)->GetStringUTFChars(e,name,NULL);if(!n)return;
    int d=r->chain[r->n-1].fd,fd=-1;struct stat a,b;
    if(!safe_name(n)||!strcmp(n,"master.key")){fail(e,"invalid delete name");goto out;}
    if(verify_root(e,r)<0)goto out;
    fd=openat(d,n,O_RDONLY|O_NOFOLLOW|O_NONBLOCK|O_CLOEXEC);
    if(fd<0&&errno!=ENOENT){sysfail(e,"openat delete target");goto out;}
    if(fd>=0){if(regular(e,fd,&a)<0||exact_name(e,d,n,&a)<0||verify_root(e,r)<0)goto out;
        if(unlinkat(d,n,0)<0){sysfail(e,"unlinkat");goto out;}}
    if(fsync(d)<0){sysfail(e,"delete parent fsync");goto out;}
    if(verify_root(e,r)<0)goto out;
    if(fstatat(d,n,&b,AT_SYMLINK_NOFOLLOW)==0 || errno!=ENOENT){fail(e,"safe absence not proven");goto out;}
out:if(fd>=0)close(fd);(*e)->ReleaseStringUTFChars(e,name,n);
}
JNIEXPORT void JNICALL Java_lab10_SafeFiles_absent0(JNIEnv *e,jclass cls,jlong handle,jstring name) {
    (void)cls;struct root *r=(struct root*)(intptr_t)handle;
    const char *n=(*e)->GetStringUTFChars(e,name,NULL);if(!n)return;
    int d=r->chain[r->n-1].fd;struct stat a;
    if(!safe_name(n)){fail(e,"invalid absence name");goto out;}
    if(verify_root(e,r)<0)goto out;
    if(fstatat(d,n,&a,AT_SYMLINK_NOFOLLOW)==0 || errno!=ENOENT){fail(e,"safe absence not proven before sync");goto out;}
    if(fsync(d)<0){sysfail(e,"absence parent fsync");goto out;}
    if(verify_root(e,r)<0)goto out;
    if(fstatat(d,n,&a,AT_SYMLINK_NOFOLLOW)==0 || errno!=ENOENT){fail(e,"safe absence not proven after sync");goto out;}
out:(*e)->ReleaseStringUTFChars(e,name,n);
}
JNIEXPORT void JNICALL Java_lab10_SafeFiles_close0(JNIEnv *e,jclass cls,jlong handle) {
    (void)e;(void)cls;free_root((struct root*)(intptr_t)handle);
}
