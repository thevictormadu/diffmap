package trial;
import com.intellij.ide.AppLifecycleListener; import com.intellij.openapi.application.ApplicationManager; import com.intellij.openapi.project.*;
import com.jetbrains.rd.framework.base.RdBindableBase; import com.jetbrains.rider.projectView.SolutionHostExtensionsKt;
import com.sun.net.httpserver.HttpServer; import java.net.InetSocketAddress; import java.util.concurrent.*;
public class Trial implements AppLifecycleListener {
  /** The map C# sent, drawn by the real window. */
  static String draw(Project project, String json) throws Exception {
    var map = (dev.codemap.model.MapModel) dev.codemap.model.MapModelKt.getMapJson().decodeFromString(dev.codemap.model.MapModel.Companion.serializer(), json);
    var grouped = dev.codemap.view.Grouping.Companion.of(map, dev.codemap.view.GroupBy.PACKAGE).apply(map, java.util.List.of());
    var options = new dev.codemap.view.ViewOptions(new dev.codemap.view.Toggles(true, false, true), java.util.Map.of(), true, true, java.util.Set.of(), null, null);
    var service = project.getService(dev.codemap.ui.CodeMapService.class); var field = service.getClass().getDeclaredField("listener"); field.setAccessible(true);
    var listener = (dev.codemap.ui.CodeMapListener) field.get(service); if (listener == null) return "window is not open\n";
    listener.mapChanged(dev.codemap.view.ProjectionKt.project(grouped, options, x -> null, x -> null), true);
    return "drew " + map.getMembers().size() + " members, " + map.getEdges().size() + " arrows\n";
  }
  static String ask(String q) throws Exception {
    var f = new CompletableFuture<String>(); long t = System.nanoTime();
    ApplicationManager.getApplication().invokeLater(() -> { try {
      var open = ProjectManager.getInstance().getOpenProjects(); if (open.length == 0) { f.complete("no project"); return; }
      var model = ((RdBindableBase) SolutionHostExtensionsKt.getSolution(open[0])).getOrCreateExtension("codeMapModel", kotlin.jvm.JvmClassMappingKt.getKotlinClass(CodeMapModel.class), CodeMapModel::new);
      if (q.equals("connected")) { f.complete("" + model.getConnected().getValue()); return; }
      boolean draw = q.startsWith("draw");
      model.ask.start(draw ? q.replaceFirst("draw", "map") : q).getResult().advise(com.jetbrains.rd.util.lifetime.Lifetime.Companion.getEternal(), r -> { try { var text = r.unwrap(); f.complete(draw && text.startsWith("{") ? draw(open[0], text) : text); } catch (Throwable e) { f.complete("FAILED " + e); } return kotlin.Unit.INSTANCE; });
    } catch (Throwable e) { f.complete("FAILED " + e); } }, com.intellij.openapi.application.ModalityState.any());
    return f.get(60, TimeUnit.SECONDS) + "ROUND TRIP " + (System.nanoTime() - t) / 1000000 + " ms\n";
  }
  @Override public void appFrameCreated(java.util.List<String> a) { try {
    var s = HttpServer.create(new InetSocketAddress("127.0.0.1", 19340), 0); s.setExecutor(Executors.newCachedThreadPool());
    s.createContext("/", x -> { String r; try { r = ask(new String(x.getRequestBody().readAllBytes(), "UTF-8")); } catch (Throwable e) { r = "FAILED " + e; } var b = r.getBytes("UTF-8"); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
    s.start(); } catch (Exception e) { throw new RuntimeException(e); } }
}
