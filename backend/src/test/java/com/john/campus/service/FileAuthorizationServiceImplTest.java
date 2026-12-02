package com.john.campus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.john.campus.common.ErrorCode;
import com.john.campus.entity.FileInfo;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.FileInfoMapper;
import com.john.campus.mapper.UserFileAuthorizationMapper;
import com.john.campus.service.impl.FileAuthorizationServiceImpl;
import java.util.HashSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;

@ExtendWith(MockitoExtension.class)
class FileAuthorizationServiceImplTest {

    private static final long FILE_ID = 103L;
    private static final long USER_ID = 207L;
    private static final int CONTENT_DEDUP = 2;

    @Mock
    private FileInfoMapper files;
    @Mock
    private UserFileAuthorizationMapper authorizations;
    @InjectMocks
    private FileAuthorizationServiceImpl service;

    @Test
    void retryKeepsOneGrantAndIncrementsReferenceOnlyWhenItIsCreated() {
        FileInfo file = normalFile();
        var authorizedUsers = new HashSet<Long>();
        when(files.selectNormalByIdForUpdate(FILE_ID)).thenReturn(file);
        when(authorizations.insertIgnore(USER_ID, FILE_ID, CONTENT_DEDUP))
                .thenAnswer(call -> authorizedUsers.add(call.getArgument(0)) ? 1 : 0);
        when(files.increaseRefCount(FILE_ID)).thenAnswer(call -> {
            file.setRefCount(file.getRefCount() + 1);
            return 1;
        });

        service.authorizeExistingFile(FILE_ID, USER_ID);
        service.authorizeExistingFile(FILE_ID, USER_ID);

        assertThat(authorizedUsers).containsExactly(USER_ID);
        assertThat(file.getRefCount()).isEqualTo(2);
        var order = inOrder(files, authorizations);
        order.verify(files).selectNormalByIdForUpdate(FILE_ID);
        order.verify(authorizations).insertIgnore(USER_ID, FILE_ID, CONTENT_DEDUP);
        order.verify(files).increaseRefCount(FILE_ID);
        order.verify(files).selectNormalByIdForUpdate(FILE_ID);
        order.verify(authorizations).insertIgnore(USER_ID, FILE_ID, CONTENT_DEDUP);
        order.verifyNoMoreInteractions();
    }

    @Test
    void unavailableFileDoesNotGrantAuthorizationOrUpdateCount() {
        when(files.selectNormalByIdForUpdate(FILE_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.authorizeExistingFile(FILE_ID, USER_ID))
                .isInstanceOfSatisfying(BusinessException.class,
                        failure -> assertThat(failure.getCode())
                                .isEqualTo(ErrorCode.FILE_TEMPORARILY_UNAVAILABLE.getCode()));

        verifyNoInteractions(authorizations);
        verify(files, never()).increaseRefCount(FILE_ID);
    }

    @Test
    void failedCountUpdateIsPropagatedAndRequiresTransactionRollback() throws NoSuchMethodException {
        when(files.selectNormalByIdForUpdate(FILE_ID)).thenReturn(normalFile());
        when(authorizations.insertIgnore(USER_ID, FILE_ID, CONTENT_DEDUP)).thenReturn(1);
        when(files.increaseRefCount(FILE_ID)).thenReturn(0);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.authorizeExistingFile(FILE_ID, USER_ID));

        var method = FileAuthorizationService.class.getMethod("authorizeExistingFile", Long.class, Long.class);
        var transaction = new AnnotationTransactionAttributeSource()
                .getTransactionAttribute(method, FileAuthorizationServiceImpl.class);
        assertThat(transaction).isNotNull();
        assertThat(transaction.rollbackOn(thrown)).isTrue();
    }

    private static FileInfo normalFile() {
        FileInfo file = new FileInfo();
        file.setId(FILE_ID);
        file.setStatus(FileInfo.STATUS_NORMAL);
        file.setRefCount(1);
        return file;
    }
}
