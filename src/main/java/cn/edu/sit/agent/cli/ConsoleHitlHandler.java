package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.hitl.ApprovalRequest;
import cn.edu.sit.agent.hitl.ApprovalResult;
import cn.edu.sit.agent.hitl.HitlHandler;
import cn.edu.sit.agent.runtime.CancellationContext;

import java.io.InterruptedIOException;
import java.io.PrintWriter;
import java.util.Locale;
import java.util.Scanner;

import static cn.edu.sit.agent.hitl.ApprovalResult.Decision;

final class ConsoleHitlHandler implements HitlHandler
{
    private final Scanner input;
    private final PrintWriter output;

    ConsoleHitlHandler(Scanner input, PrintWriter output)
    {
        this.input = input;
        this.output = output;
    }

    @Override
    public ApprovalResult request(ApprovalRequest request) throws InterruptedIOException
    {
        synchronized (input)
        {
            CancellationContext.throwIfCancelled();
            output.printf("⚠️ 请求执行 %s（%s）%n", request.call().name(), request.risk());
            if (request.target() != null) output.println("   目标 " + request.target());
            if (!request.note().isBlank()) output.println("   " + request.note());
            String arguments = request.call().arguments();
            int preview = "execute_command".equals(request.call().name()) ? arguments.length() : 1800;
            output.println("   参数 " + printable(arguments, preview));
            while (true)
            {
                output.println("   [y] 批准  [n] 拒绝  [a] 本任务放行该工具  [s] 跳过  [m] 修改参数后执行");
                output.print("> ");
                output.flush();
                if (!input.hasNextLine()) return ApprovalResult.of(Decision.REJECT);
                String answer = input.nextLine().strip().toLowerCase(Locale.ROOT);
                CancellationContext.throwIfCancelled();
                switch (answer)
                {
                    case "y" ->
                    {
                        return ApprovalResult.of(Decision.APPROVE);
                    }
                    case "n" ->
                    {
                        return ApprovalResult.of(Decision.REJECT);
                    }
                    case "a" ->
                    {
                        return ApprovalResult.of(Decision.APPROVE_ALL);
                    }
                    case "s" ->
                    {
                        return ApprovalResult.of(Decision.SKIP);
                    }
                    case "m" ->
                    {
                        output.print("输入新的单行 JSON 参数，回车取消修改 > ");
                        output.flush();
                        if (!input.hasNextLine()) return ApprovalResult.of(Decision.REJECT);
                        String changed = input.nextLine();
                        CancellationContext.throwIfCancelled();
                        if (!changed.isBlank()) return ApprovalResult.modify(changed);
                    }
                    default -> output.println("请选择 y、n、a、s 或 m。");
                }
            }
        }
    }

    private static String printable(String text, int limit)
    {
        int end = Math.min(limit, text.length());
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        var preview = new StringBuilder(end);
        for (int i = 0; i < end; i++)
        {
            char ch = text.charAt(i);
            if (Character.isISOControl(ch) || Character.getType(ch) == Character.FORMAT)
            {
                preview.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
            } else
            {
                preview.append(ch);
            }
        }
        if (end < text.length()) preview.append("…（参数预览已截断，可选择 m 输入完整替代参数）");
        return preview.toString();
    }
}
