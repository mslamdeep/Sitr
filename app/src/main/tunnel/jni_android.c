#include <jni.h>
#include "_cgo_export.h"

static JavaVM *vm;
static jclass cls;
static jmethodID protectMethod, exchangeMethod;
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *javaVM,void *unused) {
    JNIEnv *env = NULL;
    vm=javaVM;
    if ((*vm)->GetEnv(vm,(void**)&env,JNI_VERSION_1_6)!=JNI_OK) return JNI_ERR;
    jclass type=(*env)->FindClass(env,"app/sitr/local/NativeTunnel");
    if (!type) return JNI_ERR;
    cls=(*env)->NewGlobalRef(env,type);
    if (!cls) return JNI_ERR;
    protectMethod=(*env)->GetStaticMethodID(env,cls,"excludeSocket","(I)Z");
    exchangeMethod=(*env)->GetStaticMethodID(env,cls,"resolve","([B)[B");
    return (protectMethod && exchangeMethod)?JNI_VERSION_1_6:JNI_ERR;
}
static JNIEnv *attach(int *detach){
    JNIEnv *env=NULL;
    jint code=(*vm)->GetEnv(vm,(void**)&env,JNI_VERSION_1_6);
    if(code==JNI_OK)return env;
    if(code!=JNI_EDETACHED||(*vm)->AttachCurrentThread(vm,&env,NULL)!=JNI_OK)return NULL;
    *detach=1;
    return env;
}
int protect_fd(int fd) {
    int detach=0;
    JNIEnv *env=attach(&detach);
    if(!env)return 0;
    jboolean result=(*env)->CallStaticBooleanMethod(env,cls,protectMethod,(jint)fd);
    if((*env)->ExceptionCheck(env)){ (*env)->ExceptionClear(env);result=JNI_FALSE; }
    if(detach)(*vm)->DetachCurrentThread(vm);
    return result==JNI_TRUE;
}
int dns_exchange(void* data,int length,void* out,int capacity){
    int detach=0, size=0;
    JNIEnv *env=attach(&detach);
    if (!env)return 0;
    jbyteArray input=(*env)->NewByteArray(env,length);
    if (input){
        (*env)->SetByteArrayRegion(env,input,0,length,(jbyte*)data);
        jbyteArray answer=(*env)->CallStaticObjectMethod(env,cls,exchangeMethod,input);
        if (!(*env)->ExceptionCheck(env)&&answer) {
            size=(*env)->GetArrayLength(env,answer);
            if(size>capacity) size=0;
            if(size)(*env)->GetByteArrayRegion(env,answer,0,size,(jbyte*)out);
            (*env)->DeleteLocalRef(env,answer);
        }
        (*env)->DeleteLocalRef(env,input);
    }
    if((*env)->ExceptionCheck(env)){ (*env)->ExceptionClear(env);size=0; }
    if(detach)(*vm)->DetachCurrentThread(vm);
    return size;
}
JNIEXPORT jboolean JNICALL Java_app_sitr_local_NativeTunnel_start(JNIEnv *env,jclass c,jint fd){return SitrStart(fd)!=0;}
JNIEXPORT jboolean JNICALL Java_app_sitr_local_NativeTunnel_alive(JNIEnv *env,jclass c){return SitrAlive()!=0;}
JNIEXPORT void JNICALL Java_app_sitr_local_NativeTunnel_changed(JNIEnv *env,jclass c){SitrNetworkChanged();}
JNIEXPORT void JNICALL Java_app_sitr_local_NativeTunnel_stop(JNIEnv *env,jclass c){SitrStop();}

