/*
 * The ranking, for the online screens' own page (src/menu/port_tbo.c, Leaderboard).
 *
 * The matchmaking service works the ranking out of the matches the games report (port/matchmaking/supabase/ranking.ts)
 * and gives it as JSON at <service>/ranking.json: "players":[{"name":..,"tag":..,"rating":..,"tier":..,"placed":..,
 * "games":..,"wins":..,"losses":..,"bestStreak":.., ...}, ...] in the ranking's order. Port_RankingAsk fetches it on
 * a thread; the page reads the players with the calls below. What is fetched is only ever text shown and numbers: a
 * name is cut to 23 bytes and loses its control characters.
 *
 *   BT3_RANKING_FILE=<path>  the JSON is read from that file, the service is not asked (tests)
 */
#include <SDL3/SDL.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

extern int Port_HttpGetMem(const char *url, char **mem, size_t *memLen, size_t max); /* gs/net_update.c */
extern const char *Match_Url(void);                                                   /* gs/net_match.c */

#define PLAYERS 64
#define NAME 24

typedef struct {
    char name[NAME];
    char tag[8];
    char tier[16];
    int num[6]; /* RANK_ */
} Player;

typedef struct {
    int count;
    int matches;
    Player p[PLAYERS];
} Table;

static Table sShown, sFetched;
static SDL_AtomicInt sState;   /* 0 not asked, 1 asking, 2 answered (sFetched to be taken), 3 failed */
static int sShownState;        /* what the page is told: 0 loading, 1 there, -1 failed */

/* ---- just enough JSON ---- */
static const char *ws(const char *p) {
    while (*p == ' ' || *p == '\n' || *p == '\r' || *p == '\t') {
        p++;
    }
    return p;
}

/* A string's text into out (NULL: skipped); p at its opening quote. The place after it, NULL if broken. */
static const char *str(const char *p, char *out, size_t size) {
    size_t n = 0;

    for (p++; *p != '"'; p++) {
        unsigned c = (unsigned char)*p;

        if (c == '\0') {
            return NULL;
        }
        if (c == '\\') {
            p++;
            if (*p == '\0') {
                return NULL;
            }
            if (*p == 'u') { /* \uXXXX: as UTF-8 (no pairs: the service's JSON.stringify leaves those as they are) */
                unsigned v = 0;
                int k;

                for (k = 1; k <= 4; k++) {
                    char h = p[k];

                    if (!SDL_isxdigit((unsigned char)h)) {
                        return NULL;
                    }
                    v = v * 16 + (unsigned)(h <= '9' ? h - '0' : (h | 0x20) - 'a' + 10);
                }
                p += 4;
                if (v < 0x20) {
                    continue;
                }
                if (out != NULL && n + 3 < size) {
                    if (v < 0x80) {
                        out[n++] = (char)v;
                    } else if (v < 0x800) {
                        out[n++] = (char)(0xC0 | (v >> 6));
                        out[n++] = (char)(0x80 | (v & 0x3F));
                    } else {
                        out[n++] = (char)(0xE0 | (v >> 12));
                        out[n++] = (char)(0x80 | ((v >> 6) & 0x3F));
                        out[n++] = (char)(0x80 | (v & 0x3F));
                    }
                }
                continue;
            }
            c = *p == 'n' || *p == 't' || *p == 'r' ? ' ' : (unsigned char)*p;
        }
        if (c < 0x20) {
            continue;
        }
        if (out != NULL && n + 1 < size) {
            out[n++] = (char)c;
        }
    }
    if (out != NULL && size > 0) {
        while (n > 0 && ((unsigned char)out[n - 1] & 0xC0) == 0x80 && n + 1 >= size) { /* (cut inside a character) */
            n--;
        }
        out[n] = '\0';
    }
    return p + 1;
}

static const char *skip(const char *p, int depth) { /* past one value; NULL if broken */
    p = ws(p);
    if (*p == '"') {
        return str(p, NULL, 0);
    }
    if (*p == '{' || *p == '[') {
        char close = *p == '{' ? '}' : ']';

        if (depth > 16) {
            return NULL;
        }
        p = ws(p + 1);
        while (*p != close) {
            if (close == '}') {
                if (*p != '"' || (p = str(p, NULL, 0)) == NULL) {
                    return NULL;
                }
                p = ws(p);
                if (*p++ != ':') {
                    return NULL;
                }
            }
            p = skip(p, depth + 1);
            if (p == NULL) {
                return NULL;
            }
            p = ws(p);
            if (*p == ',') {
                p = ws(p + 1);
            } else if (*p != close) {
                return NULL;
            }
        }
        return p + 1;
    }
    if (*p == '\0') {
        return NULL;
    }
    while (*p != '\0' && *p != ',' && *p != '}' && *p != ']') {
        p++;
    }
    return p;
}

enum { RANK_RATING, RANK_GAMES, RANK_WINS, RANK_LOSSES, RANK_STREAK, RANK_PLACED };

static const char *player(const char *p, Player *out) {
    static const char *const kNum[5] = {"rating", "games", "wins", "losses", "bestStreak"};

    memset(out, 0, sizeof(*out));
    p = ws(p);
    if (*p != '{') {
        return NULL;
    }
    p = ws(p + 1);
    while (*p != '}') {
        char key[24];
        int k;

        if (*p != '"' || (p = str(p, key, sizeof(key))) == NULL) {
            return NULL;
        }
        p = ws(p);
        if (*p++ != ':') {
            return NULL;
        }
        p = ws(p);
        if (*p == '"' && strcmp(key, "name") == 0) {
            p = str(p, out->name, sizeof(out->name));
        } else if (*p == '"' && strcmp(key, "tag") == 0) {
            p = str(p, out->tag, sizeof(out->tag));
        } else if (*p == '"' && strcmp(key, "tier") == 0) {
            p = str(p, out->tier, sizeof(out->tier));
        } else if (strcmp(key, "placed") == 0) {
            out->num[RANK_PLACED] = *p == 't';
            p = skip(p, 0);
        } else {
            for (k = 0; k < 5; k++) {
                if (strcmp(key, kNum[k]) == 0 && (*p == '-' || SDL_isdigit((unsigned char)*p))) {
                    out->num[k] = atoi(p);
                }
            }
            p = skip(p, 0);
        }
        if (p == NULL) {
            return NULL;
        }
        p = ws(p);
        if (*p == ',') {
            p = ws(p + 1);
        } else if (*p != '}') {
            return NULL;
        }
    }
    return p + 1;
}

/* The answer's players into out; 1 if the answer is the ranking's (it may have nobody yet). */
static int parse(const char *json, Table *out) {
    const char *p = ws(json);

    memset(out, 0, sizeof(*out));
    if (*p != '{') {
        return 0;
    }
    p = ws(p + 1);
    while (*p != '}') {
        char key[24];

        if (*p != '"' || (p = str(p, key, sizeof(key))) == NULL) {
            return 0;
        }
        p = ws(p);
        if (*p++ != ':') {
            return 0;
        }
        p = ws(p);
        if (strcmp(key, "players") == 0 && *p == '[') {
            p = ws(p + 1);
            while (*p != ']') {
                Player one;

                p = player(p, &one);
                if (p == NULL) {
                    return 0;
                }
                if (out->count < PLAYERS && one.name[0] != '\0') {
                    out->p[out->count++] = one;
                }
                p = ws(p);
                if (*p == ',') {
                    p = ws(p + 1);
                } else if (*p != ']') {
                    return 0;
                }
            }
            return 1; /* (the rest is the page's: records, fighters, the last matches) */
        }
        if (strcmp(key, "matches") == 0) {
            out->matches = atoi(p);
        }
        p = skip(p, 0);
        if (p == NULL) {
            return 0;
        }
        p = ws(p);
        if (*p == ',') {
            p = ws(p + 1);
        } else if (*p != '}') {
            return 0;
        }
    }
    return 0;
}

static int SDLCALL fetch_thread(void *unused) {
    const char *file = SDL_getenv("BT3_RANKING_FILE");
    char url[512], *mem = NULL;
    size_t len = 0;
    int ok = 0;
    (void)unused;

    if (file != NULL && file[0] != '\0') {
        mem = (char *)SDL_LoadFile(file, &len);
    } else {
        SDL_snprintf(url, sizeof(url), "%s/ranking.json", Match_Url());
        if (!Port_HttpGetMem(url, &mem, &len, 262144)) {
            SDL_free(mem);
            mem = NULL;
        }
    }
    if (mem != NULL) {
        char *text = (char *)SDL_malloc(len + 1);

        if (text != NULL) {
            memcpy(text, mem, len);
            text[len] = '\0';
            ok = parse(text, &sFetched);
            SDL_free(text);
        }
        SDL_free(mem);
    }
    SDL_SetAtomicInt(&sState, ok ? 2 : 3);
    return 0;
}

/* The page opens: ask the service again (the list shown stays until the answer is there). */
void Port_RankingAsk(void) {
    SDL_Thread *t;
    int was = SDL_GetAtomicInt(&sState);

    if (was == 1 || !SDL_CompareAndSwapAtomicInt(&sState, was, 1)) {
        return;
    }
    if (sShownState != 1) {
        sShownState = 0;
    }
    t = SDL_CreateThread(fetch_thread, "bt3-ranking", NULL);
    if (t != NULL) {
        SDL_DetachThread(t);
    } else {
        SDL_SetAtomicInt(&sState, 3);
    }
}

/* 0 the answer is on its way, 1 the list is there, -1 the service did not answer. */
int Port_RankingState(void) {
    int s = SDL_GetAtomicInt(&sState);

    if (s == 2 && SDL_CompareAndSwapAtomicInt(&sState, 2, 0)) {
        sShown = sFetched;
        sShownState = 1;
    } else if (s == 3 && SDL_CompareAndSwapAtomicInt(&sState, 3, 0)) {
        if (sShownState != 1) {
            sShownState = -1;
        }
    }
    return sShownState;
}

int Port_RankingCount(void) {
    return sShown.count;
}

int Port_RankingMatches(void) {
    return sShown.matches;
}

const char *Port_RankingName(int i) {
    return i >= 0 && i < sShown.count ? sShown.p[i].name : "";
}

const char *Port_RankingTag(int i) {
    return i >= 0 && i < sShown.count ? sShown.p[i].tag : "";
}

/* The tier's id: espera (fewer than five matches), economica, premium, executiva, primeira, jatinho. */
const char *Port_RankingTier(int i) {
    return i >= 0 && i < sShown.count ? sShown.p[i].tier : "";
}

/* what: 0 rating, 1 matches, 2 wins, 3 losses, 4 the best run of wins, 5 whether placed (five matches). */
int Port_RankingNum(int i, int what) {
    return i >= 0 && i < sShown.count && what >= 0 && what < 6 ? sShown.p[i].num[what] : 0;
}
