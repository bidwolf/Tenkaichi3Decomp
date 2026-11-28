/* Android: HTTPS through the system's own (java.net.HttpURLConnection), asked for through the app's activity
   (RinhaActivity.http, port/android/java). A phone has no curl library and no `curl` program, the two ways the Linux
   build has (gs/net_match.c, gs/net_update.c). Included by those two files only. */
#ifndef PORT_ANDROID_HTTP_H
#define PORT_ANDROID_HTTP_H
#ifdef __ANDROID__
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <SDL3/SDL.h>

/* GET of `url`, or a POST of `body` (JSON) when it is not NULL; `headers`: lines "Name: value" ended by a NULL, or
   NULL. Returns the HTTP status (0: no answer) and the answer's bytes in *data (malloc'd, a 0 after them), *len. */
static int PortAndroid_Http(const char *url, const char *body, const char *const *headers, char **data, size_t *len) {
    JNIEnv *env = (JNIEnv *)SDL_GetAndroidJNIEnv(); /* (attaches this thread to Java when it is not yet) */
    jobject activity;
    jclass cls, strings;
    jmethodID method;
    jstring jurl;
    jbyteArray jbody = NULL, answer;
    jobjectArray jheaders = NULL;
    jintArray jstatus;
    jint status = 0;
    int count = 0, i;

    *data = NULL;
    *len = 0;
    if (env == NULL || (*env)->PushLocalFrame(env, 32) != 0) {
        return 0;
    }
    activity = (jobject)SDL_GetAndroidActivity(); /* (a local reference: gone with the frame) */
    if (activity == NULL) {
        (*env)->PopLocalFrame(env, NULL);
        return 0;
    }
    cls = (*env)->GetObjectClass(env, activity);
    method = (*env)->GetStaticMethodID(env, cls, "http", "(Ljava/lang/String;[B[Ljava/lang/String;[I)[B");
    if (method == NULL) {
        (*env)->ExceptionClear(env);
        (*env)->PopLocalFrame(env, NULL);
        return 0;
    }
    jurl = (*env)->NewStringUTF(env, url);
    if (body != NULL) {
        jbody = (*env)->NewByteArray(env, (jsize)strlen(body));
        (*env)->SetByteArrayRegion(env, jbody, 0, (jsize)strlen(body), (const jbyte *)body);
    }
    for (; headers != NULL && headers[count] != NULL; count++) {
    }
    if (count > 0) {
        strings = (*env)->FindClass(env, "java/lang/String");
        jheaders = (*env)->NewObjectArray(env, count, strings, NULL);
        for (i = 0; i < count; i++) {
            (*env)->SetObjectArrayElement(env, jheaders, i, (*env)->NewStringUTF(env, headers[i]));
        }
    }
    jstatus = (*env)->NewIntArray(env, 1);
    answer = (jbyteArray)(*env)->CallStaticObjectMethod(env, cls, method, jurl, jbody, jheaders, jstatus);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        answer = NULL;
    }
    if (answer != NULL) {
        jsize n = (*env)->GetArrayLength(env, answer);
        char *copy = (char *)malloc((size_t)n + 1);
        if (copy != NULL) {
            (*env)->GetByteArrayRegion(env, answer, 0, n, (jbyte *)copy);
            copy[n] = '\0';
            *data = copy;
            *len = (size_t)n;
            (*env)->GetIntArrayRegion(env, jstatus, 0, 1, &status);
        }
    }
    (*env)->PopLocalFrame(env, NULL);
    return (int)status;
}
#endif
#endif
