// SmartFeed cloud server: one binary (REST + device WebSocket hub + SQLite + embedded web UI).
//
//	go run ./cmd/server                  # http://localhost:8080
//	PUBLIC_URL=https://feeder.example.com DATA_DIR=/data ./server
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"github.com/nardaiv/SmartFeed/backend/internal/api"
	"github.com/nardaiv/SmartFeed/backend/internal/config"
	"github.com/nardaiv/SmartFeed/backend/internal/hub"
	"github.com/nardaiv/SmartFeed/backend/internal/notify"
	"github.com/nardaiv/SmartFeed/backend/internal/store"
	"github.com/nardaiv/SmartFeed/backend/internal/web"
)

func main() {
	cfg := config.Load()
	// Docker healthcheck for the distroless image (no curl): `server -healthcheck`.
	if len(os.Args) > 1 && os.Args[1] == "-healthcheck" {
		os.Exit(healthcheck(cfg.ListenAddr))
	}
	// Print a Web Push key pair for .env: `server -gen-vapid`.
	if len(os.Args) > 1 && os.Args[1] == "-gen-vapid" {
		priv, pub, err := notify.GenerateVAPID()
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		fmt.Printf("VAPID_PUBLIC_KEY=%s\nVAPID_PRIVATE_KEY=%s\n", pub, priv)
		return
	}
	slog.SetDefault(slog.New(slog.NewTextHandler(os.Stdout, &slog.HandlerOptions{Level: slog.LevelInfo})))

	st, err := store.Open(cfg.DataDir)
	if err != nil {
		slog.Error("open store", "err", err)
		os.Exit(1)
	}
	defer st.Close()

	h := hub.New()
	subject := cfg.VAPIDSubject
	if subject == "" {
		subject = cfg.PublicURL
	}
	notifier := notify.New(st, notify.Options{
		NtfyURL: cfg.NtfyURL, FCMCredFile: cfg.FCMCredFile,
		VAPIDPublic: cfg.VAPIDPublic, VAPIDPrivate: cfg.VAPIDPrivate, VAPIDSubject: subject,
	})
	srv := api.New(cfg, st, h, notifier, web.Handler())
	httpSrv := &http.Server{
		Addr:              cfg.ListenAddr,
		Handler:           srv.Routes(),
		ReadHeaderTimeout: 10 * time.Second,
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	// Retention: prune old telemetry, events, sessions, claims every hour.
	go func() {
		t := time.NewTicker(time.Hour)
		defer t.Stop()
		for {
			if err := st.Prune(ctx, cfg.RetentionDays); err != nil {
				slog.Warn("prune", "err", err)
			}
			select {
			case <-ctx.Done():
				return
			case <-t.C:
			}
		}
	}()

	go func() {
		slog.Info("listening", "addr", cfg.ListenAddr, "public_url", cfg.PublicURL, "signup", cfg.SignupEnabled)
		if err := httpSrv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			slog.Error("http", "err", err)
			stop()
		}
	}()

	<-ctx.Done()
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	httpSrv.Shutdown(shutdownCtx)
	slog.Info("bye")
}

func healthcheck(addr string) int {
	host := addr
	if strings.HasPrefix(host, ":") {
		host = "127.0.0.1" + host
	}
	c := http.Client{Timeout: 3 * time.Second}
	res, err := c.Get("http://" + host + "/healthz")
	if err != nil || res.StatusCode != http.StatusOK {
		return 1
	}
	res.Body.Close()
	return 0
}
