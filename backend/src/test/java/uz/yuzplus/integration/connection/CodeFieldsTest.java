package uz.yuzplus.integration.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import uz.yuzplus.integration.connection.AslBelgisiClient.CodeInfo;
import uz.yuzplus.integration.connection.AslBelgisiClient.ProviderException;

/** INT-1: {@code public/codes} javobini oʻqish — taxminiy maydonlar (TODO(PDF)) va tanish boʻlmagan shakl. */
class CodeFieldsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void readsKnownShapes() {
        List<CodeInfo> a = CodeFields.parse(JSON, """
                {"codes":[{"cis":"(01)04601234567893(21)ABC\\u001d93xyz","status":"introduced","ownerInn":"301234567","gtin":"04601234567893"}]}""");
        assertThat(a).containsExactly(new CodeInfo("0104601234567893" + "21ABC", Optional.empty(), Optional.of("INTRODUCED"),
                Optional.of("301234567"), Optional.of("04601234567893")));

        List<CodeInfo> b = CodeFields.parse(JSON, """
                {"data":{"items":[{"code":"X1","errorCode":"CODE_NOT_FOUND"},{"code":"X2","owner":{"tin":"1"},"product":{"gtin":"2"}}]}}""");
        assertThat(b.get(0).found()).contains(false);
        assertThat(b.get(1).ownerTin()).contains("1");
        assertThat(b.get(1).gtin()).contains("2");

        assertThat(CodeFields.parse(JSON, "[{\"code\":\"X\",\"found\":false},{\"nocode\":1},5]")).hasSize(1);
        assertThat(CodeFields.parse(JSON, "")).isEmpty();
    }

    @Test
    void otherErrorsDoNotMeanNotFound() {
        assertThat(CodeFields.parse(JSON, "[{\"code\":\"X\",\"errorCode\":\"INTERNAL\"}]").get(0).found()).isEmpty();
    }

    @Test
    void unknownShapeOrBrokenJsonIsProviderError() {
        assertThatThrownBy(() -> CodeFields.parse(JSON, "{\"foo\":1}")).isInstanceOf(ProviderException.class);
        assertThatThrownBy(() -> CodeFields.parse(JSON, "{not json")).isInstanceOf(ProviderException.class);
    }
}
